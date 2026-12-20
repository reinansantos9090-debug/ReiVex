package com.reivex.browser.downloads

import java.io.IOException
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** A bounded, cancellable preview. The confirmed transfer uses its original URL and settings. */
internal object BrowserHlsSize {
    internal data class Reply(val status: Int, val url: String, val text: String? = null, val length: Long? = null)
    internal data class Preview(val size: DownloadSizeProbe.Result, val issue: BrowserHlsReviewIssue? = null)
    private const val MAX_BYTES = 1024L * 1024
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
            }
            .build()
    }

    suspend fun inspect(url: String, headers: Map<String, String>,
        cookieProvider: DownloadCookieProvider? = null, browserProfileBound: Boolean = false): Preview =
        withContext(Dispatchers.IO) {
            inspect(url, fetch = { target, sizeOnly -> fetch(url, target, headers, sizeOnly,
                cookieProvider=cookieProvider,browserProfileBound=browserProfileBound) })
        }

    // Same transport for the explicit quality picker. Cancellation closes the
    // request when the tab changes, and the resolved URL stays the base.
    suspend fun fetchPlaylist(url: String, headers: Map<String, String>, prefixProbe: Boolean,
        cookieProvider: DownloadCookieProvider? = null, browserProfileBound: Boolean = false): Reply? =
        withContext(Dispatchers.IO) {
            // Playlist discovery follows the same owner decision as the
            // transfer: an HTTPS master may redirect to / name an HTTP
            // playlist. Credentials stay origin-scoped in applySessionHeaders.
            fetch(url, url, headers, sizeOnly = false, allowMediaHttpDowngrade = true, prefixProbe = prefixProbe,
                cookieProvider=cookieProvider,browserProfileBound=browserProfileBound)
                ?.takeIf { it.text != null }
        }

    internal suspend fun inspect(
        url: String,
        budgetMs: Long = 6_000,
        fetch: suspend (String, Boolean) -> Reply?,
    ): Preview = withTimeoutOrNull(budgetMs) { estimate(url, fetch) }
        ?: unknown("hls-preview-timeout")

    private fun unknown(source: String) = Preview(DownloadSizeProbe.Result(null, false, source))

    private suspend fun estimate(url: String, fetch: suspend (String, Boolean) -> Reply?): Preview {
        var target = url
        var rate: Long? = null
        val seen = mutableSetOf<String>()
        repeat(4) {
            if (!seen.add(target)) return unknown("hls-preview-unavailable")
            val reply = fetch(target, false) ?: return unknown("hls-preview-unavailable")
            if (reply.status in setOf(401,403)) return unknown("signed-http-${reply.status}")
            val text = reply.text?.takeIf { reply.status == 200 && it.trimStart().startsWith("#EXTM3U") }
                ?: return unknown(if (reply.status in setOf(404,410)) "hls-preview-missing" else "hls-preview-unavailable")
            val variant = DownloadSizeProbe.parseMaster(text, reply.url)
            if (variant != null) {
                if (rate == null) rate = variant.averageBandwidth?.takeIf { it > 0 } ?: variant.bandwidth
                target = variant.url
                return@repeat
            }
            if (text.lineSequence().none { it.trim() == "#EXT-X-ENDLIST" }) return unknown("hls-preview-live")
            // Only present a refusal for the exact requested media playlist.
            // A chosen child or redirect may not describe the actual transfer.
            val issue = BrowserHlsReviewIssue.fromMediaPlaylist(text)
            if (issue != null && seen.size == 1 && reply.url == url) {
                return unknown("hls-preview-unavailable").copy(issue = issue)
            }
            val plan = DownloadHlsMetadata.parse(text, reply.url) ?: return unknown("hls-preview-unavailable")
            plan.knownRangeSize?.let { return Preview(DownloadSizeProbe.Result(it, false, "hls-ranges")) }
            DownloadSizeProbe.bitrateEstimate(plan.duration, rate)?.let {
                return Preview(DownloadSizeProbe.Result(it, false, "hls-bitrate"))
            }
            // Preserve already derivable estimates for an indirect playlist,
            // but never sample segments of a leaf with an incompatible declaration.
            if (issue != null || plan.pieces.isEmpty()) return unknown("hls-preview-unavailable")
            val sections = listOf(0, plan.pieces.lastIndex / 2, plan.pieces.lastIndex).distinct()
            val lengths = coroutineScope {
                sections.map { i ->
                    async { i to (plan.pieces[i].length ?: fetch(plan.pieces[i].url, true)?.length) }
                }.awaitAll().mapNotNull { (i, n) -> n?.let { i to it } }.toMap()
            }
            val estimate = DownloadHlsMetadata.weightedEstimate(plan.pieces, lengths)
                ?: return unknown("hls-preview-unavailable")
            return Preview(DownloadSizeProbe.Result(estimate, false, "hls-segment-sample"))
        }
        return unknown("hls-preview-unavailable")
    }

    private suspend fun fetch(
        source: String, target: String, headers: Map<String, String>, sizeOnly: Boolean,
        allowMediaHttpDowngrade: Boolean = false, prefixProbe: Boolean = false,
        cookieProvider: DownloadCookieProvider? = null, browserProfileBound: Boolean = false,
    ): Reply? {
        val origin = URL(source)
        var endpoint = target
        var previousHost: String? = null
        val validatedHosts = mutableMapOf<String, List<java.net.InetAddress>>()
        repeat(4) {
            val current = URL(endpoint)
            if (!DownloadHttp.canFollowRedirect(origin, current, allowMediaHttpDowngrade)) return null
            // Same SSRF rule as the transfer engine: derived/cross-host hops
            // (variant, segment sample, redirect) must be public, pinned to
            // the validated addresses. The playlist the user opened may
            // itself live on the LAN, including when a redirect chain
            // returns to it; a host already validated keeps its pin on
            // same-host redirects instead of re-resolving unpinned.
            val crossHost = DownloadHttp.isCrossHostHop(
                origin.host, previousHost, current.host,
                derivedCrossHost = !current.host.equals(origin.host, true))
            var pinned = validatedHosts[current.host.lowercase(java.util.Locale.ROOT)]
            if (pinned == null && crossHost) {
                pinned = runCatching {
                    DownloadNetworkPolicy.resolvePublicAddresses(current.host)
                }.getOrNull() ?: return null
                validatedHosts[current.host.lowercase(java.util.Locale.ROOT)] = pinned
            }
            val hopClient = if (pinned != null) {
                client.newBuilder()
                    // Every pinned address already passed the public policy,
                    // so a dead first address may fall through to the next.
                    .retryOnConnectionFailure(true)
                    .dns(object : okhttp3.Dns {
                        override fun lookup(hostname: String) =
                            if (hostname.equals(current.host, true)) pinned
                            else DownloadNetworkPolicy.resolvePublicAddresses(hostname)
                    }).build()
            } else client
            previousHost = current.host
            val builder = Request.Builder().url(DownloadHttp.validateUrl(endpoint).toASCIIString())
                .header("User-Agent","ReiVex/Downloads").header("Accept-Encoding","identity")
            DownloadHttp.applySessionHeaders(origin, current, headers,
                effectiveDownloadCookieProvider(cookieProvider,browserProfileBound),
                put = { key, value ->
                if (key.all { it in '!'..'~' } && value.all { it == '\t' || it in ' '..'~' })
                    builder.header(key, value)
                }, browserProfileBound=browserProfileBound)
            if (sizeOnly) builder.header("Range", "bytes=0-0").header("Connection","close")
            if (prefixProbe) builder.header("Range", "bytes=0-65535")
            val response = request(builder.build(), sizeOnly, prefixProbe, hopClient) ?: return null
            val location = response.second ?: return response.first
            endpoint = runCatching { URL(current, location).toString().also { DownloadHttp.validateUrl(it) } }
                .getOrNull() ?: return null
            if (!DownloadHttp.canFollowRedirect(current, URL(endpoint), allowMediaHttpDowngrade)) return null
        }
        return null
    }

    private suspend fun request(request: Request, sizeOnly: Boolean, prefixProbe: Boolean,
        hopClient: OkHttpClient = client): Pair<Reply, String?>? =
        suspendCancellableCoroutine { continuation ->
            val call = hopClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use { r ->
                        val url = r.request.url.toString()
                        val code = r.code
                        val length = r.header("Content-Length")?.toLongOrNull() ?: -1L
                        val type = r.header("Content-Type")
                        if (code in setOf(301,302,303,307,308)) {
                            call.cancel()
                            return@use Reply(code, url) to r.header("Location")
                        }
                        if (sizeOnly) {
                            val bytes = DownloadSizeProbe.directLength(code, length, r.header("Content-Range"),
                                r.header("Content-Encoding"), type)
                            // When Range is ignored, avoid draining the full fragment.
                            call.cancel()
                            return@use Reply(code, url, length = bytes) to null
                        }
                        val contentRange = r.header("Content-Range")
                        val range = if (prefixProbe && code == 206) DownloadHttp.range(contentRange) else null
                        val validPartial = range != null && range.start == 0L && range.end < 65_536L &&
                            (length < 0L || length == range.end + 1)
                        if ((code != 200 && !validPartial) || length > MAX_BYTES ||
                            type.orEmpty().startsWith("text/html", true)) {
                            call.cancel()
                            return@use Reply(code, url) to null
                        }
                        val text = try {
                            val body = r.body?.source()
                            if (body != null && body.request(7) &&
                                body.buffer.snapshot(minOf(64L, body.buffer.size).toInt()).utf8().trimStart().startsWith("#EXTM3U") &&
                                !body.request((range?.let { it.end + 1 } ?: MAX_BYTES) + 1)) {
                                val bodyBytes = body.buffer.size
                                if (range == null || bodyBytes == range.end + 1)
                                    browserPlaylistText(body.readUtf8(), code, contentRange)
                                else null
                            } else {
                                call.cancel()
                                null
                            }
                        } catch (_: IOException) { null }
                        Reply(code, url, text) to null
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }
}
