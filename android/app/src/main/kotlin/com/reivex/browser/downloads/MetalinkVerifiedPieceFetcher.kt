package com.reivex.browser.downloads

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

/** Fetches one reviewed piece, not an entire download, without browsing-session state. */
internal object MetalinkVerifiedPieceFetcher {
    sealed interface Result {
        data class Ready(val stage: MetalinkVerifiedPieceStage) : Result
        data class Failed(
            val reason: Reason,
            val httpStatus: Int? = null,
            val responseRejection: MetalinkPieceResponsePolicy.Rejection? = null,
            val pieceRejection: MetalinkVerifiedPieceStage.Rejection? = null,
            // A 429/503 is terminal for this attempt: the queue must honor cooldown before another request.
            val retryAfterDelayMillis: Long? = null,
        ) : Result
    }

    enum class Reason { SOURCE_NOT_ALLOWED, INVALID_PIECE, INSUFFICIENT_BUDGET, RESPONSE_REJECTED, PIECE_REJECTED, IO }

    private val client by lazy { clientBuilder().build() }

    private class Attempt {
        var retryAfterDelayMillis: Long? = null
    }

    fun fetch(
        source: String,
        approvedSources: Set<String>,
        table: MetalinkPieceTable,
        pieceIndex: Int,
        privateDirectory: File,
        maxStagedBytes: Long,
        onBodyRead: (Int) -> Unit = {},
        onCallCreated: (Call) -> Unit = {},
        checkActive: () -> Unit = {},
    ): Result = fetchWithTransport(source, approvedSources, table, pieceIndex, privateDirectory, maxStagedBytes,
        client, onBodyRead, onCallCreated, checkActive)

    // A test seam for synthetic responses and loopback-only tests; fetch() always uses the fixed client.
    internal fun fetchWithTransport(
        source: String,
        approvedSources: Set<String>,
        table: MetalinkPieceTable,
        pieceIndex: Int,
        privateDirectory: File,
        maxStagedBytes: Long,
        calls: Call.Factory,
        onBodyRead: (Int) -> Unit = {},
        onCallCreated: (Call) -> Unit = {},
        checkActive: () -> Unit = {},
    ): Result {
        checkActive()
        val url = source.takeIf { it in approvedSources }?.let(::reviewedHttpsUrl)
            ?: return Result.Failed(Reason.SOURCE_NOT_ALLOWED)
        val range = table.rangeFor(pieceIndex) ?: return Result.Failed(Reason.INVALID_PIECE)
        if (range.last - range.first + 1 > maxStagedBytes) return Result.Failed(Reason.INSUFFICIENT_BUDGET)
        val attempt = Attempt()
        val request = Request.Builder().url(url).get()
            .tag(Attempt::class.java, attempt)
            .header("Range", "bytes=${range.first}-${range.last}")
            .header("Accept-Encoding", "identity")
            .header("Connection", "close")
            .cacheControl(CacheControl.Builder().noCache().noStore().build())
            .build()
        val call = calls.newCall(request)
        var verified: MetalinkVerifiedPieceStage? = null
        var handedOff = false
        var cancellation: CancellationException? = null
        try {
            onCallCreated(call)
            checkActive()
            call.execute().use { response ->
                try {
                    checkActive()
                    if (response.request.url != url || response.request.method != request.method) {
                        return Result.Failed(Reason.SOURCE_NOT_ALLOWED)
                    }
                    val rawHeaders = response.headers.map { it.first to it.second }
                    val rejection = MetalinkPieceResponsePolicy.rejection(response.code, range, table.fileSize, rawHeaders)
                    if (rejection != null) {
                        val cooldown = attempt.retryAfterDelayMillis ?: retryDelayForRateLimit(response)
                        return Result.Failed(Reason.RESPONSE_REJECTED, response.code, responseRejection = rejection,
                            retryAfterDelayMillis = cooldown)
                    }
                    val body = response.body ?: return Result.Failed(Reason.IO)
                    when (val staged = MetalinkVerifiedPieceStage.stage(
                        table, pieceIndex, ObservedPieceBody(body.byteStream(), onBodyRead), privateDirectory,
                        maxStagedBytes, checkActive,
                    )) {
                        is MetalinkVerifiedPieceStage.Result.Ready -> verified = staged.stage
                        is MetalinkVerifiedPieceStage.Result.Rejected -> return Result.Failed(
                            Reason.PIECE_REJECTED, response.code, pieceRejection = staged.reason,
                        )
                    }
                } finally {
                    // Do not drain a redirect, ignored range, or failed body just to reuse its socket.
                    if (verified == null) call.cancel()
                }
            }
            checkActive()
            val stage = checkNotNull(verified)
            handedOff = true
            return Result.Ready(stage)
        } catch (cancelled: CancellationException) {
            cancellation = cancelled
            throw cancelled
        } catch (_: IOException) {
            // DNS/TLS/socket or staging details may contain a signed URL or private path.
            checkActive()
            return Result.Failed(Reason.IO)
        } finally {
            if (!handedOff) {
                call.cancel()
                // The stage reports cleanup failures; never put a raw private path in a fetch result.
                try { verified?.close() } catch (_: IOException) {
                    cancellation?.addSuppressed(IOException("Could not remove the private piece stage."))
                }
            }
        }
    }

    private class ObservedPieceBody(
        private val input: InputStream, private val onBodyRead: (Int) -> Unit,
    ) : InputStream() {
        override fun read(): Int = input.read().also { if (it >= 0) onBodyRead(1) }
        override fun read(target: ByteArray, offset: Int, length: Int): Int =
            input.read(target, offset, length).also { if (it > 0) onBodyRead(it) }
    }

    internal fun clientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val result = Dns.SYSTEM.lookup(hostname)
                if (result.isEmpty() || !result.all(::publicAddress)) {
                    throw UnknownHostException("The approved HTTPS host did not resolve exclusively to public addresses.")
                }
                return result
            }
        })
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .cache(null)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        // Avoid HTTP/2 coalescing follow-ups and sever the connection after this single request.
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val reply = chain.proceed(chain.request())
            // Capture only the bounded delay; stripping 503's raw header prevents OkHttp's built-in
            // immediate follow-up for Retry-After: 0 (and parsing malformed or overflowing numbers).
            chain.request().tag(Attempt::class.java)?.retryAfterDelayMillis = retryDelayForRateLimit(reply)
            if (reply.code == 503) reply.newBuilder().removeHeader("Retry-After").build() else reply
        }

    private fun retryDelayForRateLimit(response: Response): Long? {
        if (response.code !in setOf(429, 503)) return null
        val value = response.headers.values("Retry-After").singleOrNull()?.trim() ?: return null
        // HTTP delay-seconds are decimal digits only; trusted date parsing stays in the queue policy.
        if (value.length !in 1..128 || (value.first() !in '0'..'9' && value.first() !in 'A'..'Z')) return null
        if (value.all { it in '0'..'9' }) {
            val noLeadingZeroes = value.trimStart('0')
            if (noLeadingZeroes.length > 5) return 86_400_000L
        }
        return DownloadRetryPolicy.retryAfterDelay(value, System.currentTimeMillis())
    }

    internal fun acceptsReviewedSource(source: String): Boolean = reviewedHttpsUrl(source) != null

    private fun reviewedHttpsUrl(source: String): HttpUrl? {
        if (source.length !in 1..16_384 || source.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) {
            return null
        }
        val parsed = try { URI(source) } catch (_: java.net.URISyntaxException) { return null }
        if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.rawUserInfo != null ||
            parsed.rawFragment != null || parsed.port !in -1..65535 || parsed.port == 0) return null
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return null
        val labels = host.split('.')
        // Only real DNS names can reach the checked DNS implementation. OkHttp can bypass DNS for IP literals.
        if (host.length > 253 || labels.size < 2 || labels.last().firstOrNull()?.let { it in 'a'..'z' } != true ||
            labels.any { it.length !in 1..63 || it.startsWith('-') || it.endsWith('-') ||
                it.any { char -> char !in 'a'..'z' && char !in '0'..'9' && char != '-' } } ||
            labels.last() in localTlds || host == "home.arpa" || host.endsWith(".home.arpa")
        ) return null
        val outbound = source.toHttpUrlOrNull() ?: return null
        // Refuse surprising canonicalization of a reviewed path or signature-bearing query.
        return outbound.takeIf {
            it.isHttps && it.host == host && it.port == (if (parsed.port < 0) 443 else parsed.port) &&
                it.encodedPath == parsed.rawPath.ifEmpty { "/" } && it.encodedQuery == parsed.rawQuery &&
                it.encodedUsername.isEmpty() && it.encodedPassword.isEmpty()
        }
    }

    private val localTlds = setOf("localhost", "local", "internal", "test", "invalid", "example", "onion", "lan", "home")

    internal fun publicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val octets = address.address.map { it.toInt() and 255 }
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]
        if (octets.size == 4) {
            return when (a) {
                0, 10, 127 -> false
                100 -> b !in 64..127
                169 -> b != 254
                172 -> b !in 16..31
                192 -> !((b == 0 && c in setOf(0, 2)) || (b == 88 && c == 99) || b == 168)
                198 -> !(b in 18..19 || (b == 51 && c == 100))
                203 -> !(b == 0 && c == 113)
                else -> a < 224
            }
        }
        if (octets.size != 16 || address !is Inet6Address || address.scopeId != 0 ||
            address.scopedInterface != null) return false
        // Accept only ordinary IPv6 global unicast; reject mapped, local and special-purpose ranges.
        return a in 0x20..0x3f && !(a == 0x20 &&
            (b == 0x02 || (b == 0x01 && (c <= 0x01 || (c == 0x0d && octets[3] == 0xb8))))) &&
            !(a == 0x3f && b == 0xff && c <= 0x0f)
    }
}
