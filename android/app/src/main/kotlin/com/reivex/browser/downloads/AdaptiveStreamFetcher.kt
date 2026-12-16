package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadTransferProxy

import java.io.IOException
import java.io.OutputStream

/** All adaptive HTTP stays in the app, with the original URL as credential origin. */
internal class AdaptiveStreamFetcher(
    private val assembly: AdaptiveStreamAssembly,
    private val origin: String,
    private val headers: Map<String, String>,
    private val cookies: DownloadCookieProvider?,
    private val profileBound: Boolean,
    private val allowMediaHttpDowngrade: Boolean,
    private val useOkHttp: Boolean,
    private val pacer: DownloadChunkPacer? = null,
    private val transferProxy: DownloadTransferProxy? = null,
) {
    var beforeMediaBody: ((immediately: Boolean) -> Unit)? = null

    suspend fun read(
        url: String, output: OutputStream, limit: Long, span: DownloadHls.ByteSpan? = null,
        decrypt: javax.crypto.Cipher? = null,
        sensitiveResource: Boolean = false,
    ): String {
        assembly.checkActive()
        if (sensitiveResource) DownloadHttp.validateSensitiveResourceUrl(origin, url)
        beforeMediaBody?.invoke(true)
        val connection = DownloadHttp.connect(url, headers, span?.start ?: 0L, null,
            end = span?.end, credentialOrigin = origin,
            allowMediaHttpDowngrade = allowMediaHttpDowngrade && !sensitiveResource,
            redirectCookieProvider = effectiveDownloadCookieProvider(cookies, profileBound),
            useOkHttp = useOkHttp, browserProfileBound = profileBound, transferProxy = transferProxy)
        try {
            val status = connection.responseCode
            throwIfRetryableDownloadHttpStatus(status) { connection.getHeaderField("Retry-After") }
            if (if (span == null) !DownloadHttp.isCompleteResourceResponse(status, connection.getHeaderField("Content-Range"))
                else status != 206)
                throw IOException("Parte adaptativa não foi entregue integralmente (HTTP $status)")
            if (span != null) {
                val range = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                if (range == null || range.start != span.start || range.end != span.end)
                    throw IOException("Faixa adaptativa incorreta")
            }
            val counted = BoundedAdaptiveWireBody(connection.inputStream, span?.length)
            val body = if (decrypt == null) counted else javax.crypto.CipherInputStream(counted, decrypt)
            body.use { assembly.copyPart(it, output, limit, pacer, beforeMediaBody) }
            val wireBytes = counted.received
            if (connection.contentLengthLong >= 0 && connection.contentLengthLong != wireBytes ||
                span != null && wireBytes != span.length)
                throw IOException("Parte adaptativa incompleta")
            return connection.url.toString()
        } finally {
            connection.disconnect()
        }
    }
}
