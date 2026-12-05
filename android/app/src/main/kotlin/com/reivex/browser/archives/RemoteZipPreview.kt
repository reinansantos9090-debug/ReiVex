package com.reivex.browser.archives

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.withTimeout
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

/** At most a suffix request and one missing part of the central directory. */
internal suspend fun previewRemoteZip(
    url: HttpUrl,
    client: Call.Factory = RemoteZipNetwork.client,
): List<ArchivePreviewRow> = withRemoteZipRequests(url, client) { request ->
    RemoteZipChannel(request::previewRange).use { ArchiveIndex.read(it, request::checkActive) }
}

internal class RemoteZipIndexed internal constructor(
    internal val url: HttpUrl,
    internal val representation: Representation,
    val rows: List<ArchivePreviewRow>,
    internal val members: Map<Int, ArchiveMemberIndex>,
    private val leaves: Map<Int, String>,
) {
    fun saveName(index: Int): String? = leaves[index]
}

internal suspend fun indexRemoteZipForExport(
    url: HttpUrl,
    client: Call.Factory = RemoteZipNetwork.client,
): RemoteZipIndexed = withRemoteZipRequests(url, client) { request ->
    RemoteZipChannel(request::previewRange).use { channel ->
        val index = ArchiveIndex.readIndexed(channel, request::checkActive)
        val counts = index.rows.groupingBy {
            Normalizer.normalize(it.rawName.removeSuffix("/"), Normalizer.Form.NFC).lowercase(Locale.ROOT)
        }.eachCount()
        val candidates = linkedMapOf<Int, ArchiveMemberIndex>()
        val names = linkedMapOf<Int, String>()
        index.members.forEachIndexed { i, member ->
            if (member == null) return@forEachIndexed
            val row = index.rows[i]
            val key = Normalizer.normalize(row.rawName, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            if (counts[key] != 1) return@forEachIndexed
            val leaf = RemoteZipMemberPolicy.safeLeaf(row, member) ?: return@forEachIndexed
            candidates[i] = member
            names[i] = leaf
        }
        RemoteZipIndexed(url, channel.entity, index.rows, candidates, names)
    }
}

/** The caller owns private staging, and must not publish it until validation succeeds. */
internal suspend fun extractRemoteZipMember(
    preview: RemoteZipIndexed, index: Int, output: OutputStream,
    client: Call.Factory = RemoteZipNetwork.client,
) {
    val entry = preview.members[index] ?: throw IOException("Unsupported ZIP member")
    withTimeout(24_000L) {
        withRemoteZipRequests(preview.url, client) { request ->
            val headerEnd = entry.offset + RemoteZipMemberPolicy.FIXED_HEADER_BYTES
            val fixed = request.previewRange(ZipRange(entry.offset, headerEnd), preview.representation).data
            val local = RemoteZipMemberPolicy.localHeader(entry, fixed)
            val variable = request.previewRange(ZipRange(headerEnd, local.dataOffset), preview.representation).data
            RemoteZipMemberPolicy.validateName(entry, local, variable)
            if (entry.compressedSize == 0L) {
                RemoteZipMemberPolicy.verifyPayload(entry, ByteArray(0).inputStream(), output, request::checkActive)
            } else {
                request.run(ZipRange(local.dataOffset, local.dataOffset + entry.compressedSize), preview.representation) { response ->
                    val payload = validateRange(response, ZipRange(local.dataOffset, local.dataOffset + entry.compressedSize),
                        preview.representation, RemoteZipMemberPolicy.MAX_COMPRESSED)
                    RemoteZipMemberPolicy.verifyPayload(entry, payload.stream, output, request::checkActive)
                }
            }
        }
    }
}

private suspend fun <T> withRemoteZipRequests(
    url: HttpUrl, client: Call.Factory, block: (RemoteZipRequests) -> T,
): T = withContext(Dispatchers.IO) {
    require(url.isHttps && url.username.isEmpty() && url.password.isEmpty())
    suspendCancellableCoroutine { continuation ->
        val activeCall = AtomicReference<Call?>()
        continuation.invokeOnCancellation { activeCall.get()?.cancel() }
        try {
            val requests = RemoteZipRequests(url, client, activeCall) {
                if (!continuation.isActive) throw CancellationException()
            }
            continuation.resumeWith(Result.success(block(requests)))
        } catch (error: Exception) {
            continuation.resumeWith(Result.failure(error))
        }
    }
}

private class RemoteZipRequests(
    val url: HttpUrl, val client: Call.Factory, val activeCall: AtomicReference<Call?>,
    val checkActive: () -> Unit,
) {
    fun previewRange(range: ZipRange, known: Representation?): ReceivedRange =
        run(range, known) { readRange(it, range, known, checkActive) }

    fun <T> run(range: ZipRange, known: Representation?, consume: (Response) -> T): T {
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
                return consume(response).also { complete = true }
            } finally {
                // Don't drain a full response or a failed/truncated stream.
                if (!complete) call.cancel()
                response.close()
            }
        } finally {
            activeCall.set(null)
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

internal data class Representation(val total: Long, val tag: String)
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

private data class RangePayload(val representation: Representation, val start: Long, val length: Long, val stream: InputStream)

private fun validateRange(
    response: Response, expected: ZipRange, known: Representation?, maxLength: Long,
): RangePayload {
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
    if (length > maxLength) invalidRange()
    val declared = response.headers("Content-Length")
    if (declared.isNotEmpty() && declared.singleOrNull()?.takeIf(contentLength::matches)?.toLongOrNull() != length) {
        invalidRange()
    }
    val body = response.body ?: invalidRange()
    if (body.contentLength() != -1L && body.contentLength() != length) invalidRange()

    return RangePayload(representation, start, length, body.byteStream())
}

private fun readRange(
    response: Response, expected: ZipRange, known: Representation?, checkActive: () -> Unit,
): ReceivedRange {
    val range = validateRange(response, expected, known,
        maxOf(ArchiveIndex.MAX_END_BYTES, ArchiveIndex.MAX_DIRECTORY_BYTES).toLong())
    val data = ByteArray(range.length.toInt())
    val stream = range.stream
    var offset = 0
    while (offset < data.size) {
        checkActive()
        val count = stream.read(data, offset, data.size - offset)
        if (count <= 0) invalidRange()
        offset += count
    }
    checkActive()
    if (stream.read() != -1) invalidRange()
    return ReceivedRange(range.representation, range.start, data)
}

/** A read-only cursor. The existing parser decides where the central directory starts. */
private class RemoteZipChannel(
    private val fetch: (ZipRange, Representation?) -> ReceivedRange,
) : SeekableByteChannel {
    private val tail = fetch(ZipRange(-1, ArchiveIndex.MAX_END_BYTES.toLong()), null)
    val entity: Representation get() = tail.entity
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
