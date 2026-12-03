package com.reivex.browser.downloads

import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

internal data class LinkCheckHeaders(
    val status: Int,
    val contentLength: String? = null,
    val contentRange: String? = null,
    val contentEncoding: String? = null,
    val contentType: String? = null,
    val transferEncoding: String? = null,
) {
    val identity: Boolean
        get() = contentEncoding.isNullOrBlank() || contentEncoding.trim().equals("identity", ignoreCase = true)

    val length: Long?
        get() = contentLength?.trim()?.toLongOrNull()?.takeIf {
            it >= 0L && identity && transferEncoding.isNullOrBlank()
        }
}

internal enum class LinkCheckRange {
    VERIFIED, IGNORED, UNVERIFIED, NOT_APPLICABLE, NOT_TESTED,
}

internal enum class LinkCheckFailure {
    TIMEOUT, DNS, TLS, NETWORK,
}

internal data class LinkCheckResult(
    val headStatus: Int,
    val rangeStatus: Int? = null,
    val sizeBytes: Long? = null,
    val range: LinkCheckRange = LinkCheckRange.NOT_TESTED,
    val rangeFailure: LinkCheckFailure? = null,
)

internal fun validateLinkCheckUrl(input: String): URI {
    require(input.length <= 16_384 && input.none { it.code < 32 || it.code == 127 })
    val uri = DownloadHttp.validateUrl(input)
    require(uri.port in -1..65_535 && uri.port != 0)
    return uri
}

internal fun linkCheckFailure(error: IOException): LinkCheckFailure = when (error) {
    is SSLException -> LinkCheckFailure.TLS
    is UnknownHostException -> LinkCheckFailure.DNS
    is InterruptedIOException -> LinkCheckFailure.TIMEOUT
    else -> LinkCheckFailure.NETWORK
}

private val noRangeSize = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)

/**
 * At most two requests to the exact user-entered resource. Probe a nonzero byte offset,
 * since a server accepting a prefix does not necessarily support resuming a transfer.
 * All claims are based on HTTP headers, not privileges, cookies, or Accept-Ranges hints.
 */
internal suspend fun checkDownloadLink(
    url: URI,
    request: suspend (URI, String?) -> LinkCheckHeaders = DownloadLinkCheckNetwork::headers,
): LinkCheckResult {
    val head = request(url, null)
    val headSize = head.length.takeIf { head.status == 200 }
    if (head.status == 204 || head.status == 205) {
        return LinkCheckResult(head.status, sizeBytes = 0L, range = LinkCheckRange.NOT_APPLICABLE)
    }
    if (headSize != null && headSize <= 1L) {
        return LinkCheckResult(head.status, sizeBytes = headSize, range = LinkCheckRange.NOT_APPLICABLE)
    }
    // Do not follow a redirect or retry access denials, throttling, or service failures.
    if (head.status !in setOf(200, 405, 501)) return LinkCheckResult(head.status)
    val partial = try {
        request(url, "bytes=1-1")
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        return LinkCheckResult(head.status, sizeBytes = headSize, range = LinkCheckRange.UNVERIFIED,
            rangeFailure = linkCheckFailure(e))
    }

    val returnedRange = DownloadHttp.range(partial.contentRange)
    val fitsRequestedByte = partial.status == 206 && partial.identity &&
        partial.contentType?.substringBefore(';')?.trim()
            ?.equals("multipart/byteranges", ignoreCase = true) != true &&
        returnedRange?.start == 1L && returnedRange.end == 1L &&
        (partial.contentLength == null || partial.length == 1L)
    val unsatisfiedSize = if (partial.status == 416 && partial.identity) {
        noRangeSize.matchEntire(partial.contentRange?.trim().orEmpty())?.groupValues?.get(1)?.toLongOrNull()
    } else null

    return when {
        fitsRequestedByte && returnedRange != null -> {
            if (headSize != null && returnedRange.total != headSize) {
                // The two requests reported conflicting sizes. Do not certify a single
                // representation or promote either size as authoritative.
                LinkCheckResult(head.status, partial.status, range = LinkCheckRange.UNVERIFIED)
            } else LinkCheckResult(head.status, partial.status, returnedRange.total, LinkCheckRange.VERIFIED)
        }
        partial.status == 200 -> {
            // 200 in response to the Range request means the range was not honored.
            val consistentLength = if (headSize == null || partial.length == null || headSize == partial.length) {
                partial.length ?: headSize
            } else null
            LinkCheckResult(head.status, partial.status, consistentLength, LinkCheckRange.IGNORED)
        }
        unsatisfiedSize != null && unsatisfiedSize <= 1L && (headSize == null || headSize == unsatisfiedSize) ->
            LinkCheckResult(head.status, partial.status, unsatisfiedSize, LinkCheckRange.NOT_APPLICABLE)
        unsatisfiedSize != null && headSize != null && unsatisfiedSize != headSize ->
            LinkCheckResult(head.status, partial.status, range = LinkCheckRange.UNVERIFIED)
        else -> LinkCheckResult(head.status, partial.status, unsatisfiedSize ?: headSize, LinkCheckRange.UNVERIFIED)
    }
}

private object DownloadLinkCheckNetwork {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            // Keep this ad-hoc request off coalesced HTTP/2 origins (421 can otherwise retry).
            .protocols(listOf(Protocol.HTTP_1_1))
            .addNetworkInterceptor { chain ->
                val reply = chain.proceed(chain.request())
                // OkHttp 4.12 follows 503 + Retry-After: 0 even when connection retries are disabled.
                // This checker reports the actual 503 and never immediately retries it.
                if (reply.code == 503) reply.newBuilder().removeHeader("Retry-After").build() else reply
            }
            .build()
    }

    suspend fun headers(url: URI, range: String?): LinkCheckHeaders = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url.toASCIIString())
            .header("Accept-Encoding", "identity")
            .header("Connection", "close")
            .header("User-Agent", "ReiVex/LinkCheck")
            .apply {
                if (range == null) head()
                else {
                    get()
                    header("Range", range)
                }
            }.build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val headers = LinkCheckHeaders(response.code, response.header("Content-Length"),
                    response.header("Content-Range"), response.header("Content-Encoding"),
                    response.header("Content-Type"), response.header("Transfer-Encoding"))
                // Never open the body. Cancel a GET before closing it so HTTP/1 does
                // not drain the response to reuse the connection if Range was ignored.
                if (range != null) call.cancel()
                response.close()
                if (continuation.isActive) continuation.resume(headers)
            }
        })
    }
}
