package com.reivex.browser.archives

import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

internal const val MAX_REMOTE_ZIP_URL_LENGTH = 16_384

internal fun remoteZipUrl(input: String): HttpUrl? {
    if (input.length > MAX_REMOTE_ZIP_URL_LENGTH || input.any { it.isISOControl() }) return null
    val trimmed = input.trim()
    val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
    // URI validation also catches an explicit but empty userinfo that HttpUrl normalizes away.
    if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.rawAuthority.isNullOrEmpty() ||
        '@' in parsed.rawAuthority || parsed.rawUserInfo != null || parsed.port !in -1..65_535 || parsed.port == 0
    ) return null
    return trimmed.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
        ?.newBuilder()?.fragment(null)?.build()
}

internal enum class RemoteZipFailure {
    RANGE_UNSUPPORTED, INVALID_RANGE, NO_STRONG_VALIDATOR, CHANGED, REDIRECT, ACCESS_DENIED, SERVER,
}

internal class RemoteZipException(val failure: RemoteZipFailure, val status: Int? = null) : IOException()

/** At most a suffix request and one missing part of the central directory. Nothing is written to disk. */
internal suspend fun previewRemoteZip(
    url: HttpUrl,
    client: Call.Factory = RemoteZipNetwork.client,
): List<ArchivePreviewRow> = withContext(Dispatchers.IO) {
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
    suspendCancellableCoroutine { continuation ->
        val activeCall = AtomicReference<Call?>()
        continuation.invokeOnCancellation { activeCall.get()?.cancel() }
        fun checkActive() {
            if (!continuation.isActive) throw CancellationException()
        }

        try {
            val source = RemoteZipChannel { range, known ->
                checkActive()
                val request = Request.Builder().url(url).get()
                    .header("Accept-Encoding", "identity")
                    .header("Range", range.header)
                    .apply { known?.let { header("If-Match", it.tag) } }
                    .build()
                val call = client.newCall(request)
                activeCall.set(call)
                try {
                    checkActive()
                    val response = call.execute()
                    var complete = false
                    try {
                        readRange(response, range, known, ::checkActive).also { complete = true }
                    } finally {
                        // Closing an unread HTTP/1 response otherwise tries to drain it. In particular
                        // never drain a 200 from a server that ignored the Range or an error response.
                        if (!complete) call.cancel()
                        response.close()
                    }
                } finally {
                    activeCall.set(null)
                }
            }
            val rows = source.use { ArchiveIndex.read(it, ::checkActive) }
            continuation.resumeWith(Result.success(rows))
        } catch (error: Exception) {
            continuation.resumeWith(Result.failure(error))
        }
    }
}

private object RemoteZipNetwork {
    val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .proxy(Proxy.NO_PROXY)
            // Avoid automatic HTTP/2 coalescing follow-ups and the 503 Retry-After: 0 special case.
            .protocols(listOf(Protocol.HTTP_1_1))
            .addNetworkInterceptor { chain ->
                val reply = chain.proceed(chain.request())
                if (reply.code == 503) reply.newBuilder().removeHeader("Retry-After").build() else reply
            }
            .build()
    }
}

private data class Representation(val total: Long, val tag: String)
private data class ZipRange(val start: Long, val limit: Long) {
    val header: String
        get() = if (start < 0L) "bytes=-$limit" else "bytes=$start-${limit - 1L}"
}
private data class ReceivedRange(val entity: Representation, val start: Long, val data: ByteArray) {
    val limit: Long get() = start + data.size
}

private val contentRange = Regex("""bytes (\d{1,19})-(\d{1,19})/(\d{1,19})""", RegexOption.IGNORE_CASE)
private val contentLength = Regex("""\d{1,19}""")
// The validator is copied into a request header, so restrict the opaque tag to visible ASCII.
private val strongTag = Regex("\"[\\x21\\x23-\\x7e]*\"")

private fun invalidRange(): Nothing = throw RemoteZipException(RemoteZipFailure.INVALID_RANGE)

private fun readRange(
    response: Response,
    expected: ZipRange,
    known: Representation?,
    checkActive: () -> Unit,
): ReceivedRange {
    if (response.code != 206) {
        val reason = when (response.code) {
            200, 416 -> RemoteZipFailure.RANGE_UNSUPPORTED
            412 -> RemoteZipFailure.CHANGED
            401, 403, 407 -> RemoteZipFailure.ACCESS_DENIED
            in 300..399 -> RemoteZipFailure.REDIRECT
            else -> RemoteZipFailure.SERVER
        }
        throw RemoteZipException(reason, response.code)
    }
    val encoding = response.headers("Content-Encoding")
    if (encoding.isNotEmpty() && encoding.singleOrNull()?.equals("identity", ignoreCase = true) != true) invalidRange()
    val types = response.headers("Content-Type")
    if (types.size > 1 || types.singleOrNull()?.substringBefore(';')?.trim()
            ?.equals("multipart/byteranges", ignoreCase = true) == true
    ) invalidRange()

    val tag = response.headers("ETag").singleOrNull()?.takeIf(strongTag::matches)
        ?: throw RemoteZipException(RemoteZipFailure.NO_STRONG_VALIDATOR)
    val span = response.headers("Content-Range").singleOrNull()?.let(contentRange::matchEntire) ?: invalidRange()
    val start = span.groupValues[1].toLongOrNull() ?: invalidRange()
    val last = span.groupValues[2].toLongOrNull() ?: invalidRange()
    val total = span.groupValues[3].toLongOrNull() ?: invalidRange()
    if (total <= 0 || start > last || last >= total) invalidRange()
    val representation = Representation(total, tag)
    if (known != null && known != representation) throw RemoteZipException(RemoteZipFailure.CHANGED)
    if (expected.start < 0) {
        if (start != (total - expected.limit).coerceAtLeast(0L) || last != total - 1) invalidRange()
    } else if (start != expected.start || last != expected.limit - 1) {
        invalidRange()
    }
    val length = last - start + 1
    if (length > maxOf(ArchiveIndex.MAX_END_BYTES, ArchiveIndex.MAX_DIRECTORY_BYTES)) invalidRange()
    val declared = response.headers("Content-Length")
    if (declared.isNotEmpty() && declared.singleOrNull()?.takeIf(contentLength::matches)?.toLongOrNull() != length) {
        invalidRange()
    }
    val body = response.body ?: invalidRange()
    if (body.contentLength() != -1L && body.contentLength() != length) invalidRange()

    val data = ByteArray(length.toInt())
    val stream = body.byteStream()
    var offset = 0
    while (offset < data.size) {
        checkActive()
        val count = stream.read(data, offset, data.size - offset)
        if (count <= 0) invalidRange()
        offset += count
    }
    checkActive()
    if (stream.read() != -1) invalidRange()
    return ReceivedRange(representation, start, data)
}

/** A read-only cursor. The existing parser decides where the central directory starts. */
private class RemoteZipChannel(
    private val fetch: (ZipRange, Representation?) -> ReceivedRange,
) : SeekableByteChannel {
    private val tail = fetch(ZipRange(-1, ArchiveIndex.MAX_END_BYTES.toLong()), null)
    private var prefix: ReceivedRange? = null
    private var open = true
    private var at = 0L

    override fun isOpen() = open
    override fun close() { open = false }
    override fun size(): Long { checkOpen(); return tail.entity.total }
    override fun position(): Long { checkOpen(); return at }
    override fun position(newPosition: Long): SeekableByteChannel = apply {
        checkOpen()
        require(newPosition >= 0L)
        at = newPosition
    }

    override fun read(dst: ByteBuffer): Int {
        checkOpen()
        if (!dst.hasRemaining()) return 0
        if (at >= size()) return -1
        val region = if (at >= tail.start) {
            tail
        } else {
            prefix?.takeIf { at >= it.start && at < it.limit } ?: run {
                val remaining = minOf(dst.remaining().toLong(), tail.start - at)
                // Never honor any additional probe or overlong read outside the parser contract.
                if (prefix != null || remaining > ArchiveIndex.MAX_DIRECTORY_BYTES) invalidRange()
                fetch(ZipRange(at, at + remaining), tail.entity).also { prefix = it }
            }
        }
        val count = minOf(dst.remaining().toLong(), region.limit - at).toInt()
        dst.put(region.data, (at - region.start).toInt(), count)
        at += count
        return count
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()
    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
    private fun checkOpen() { if (!open) throw ClosedChannelException() }
}
