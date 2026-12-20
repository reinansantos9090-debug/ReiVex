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
    private val jobCookieJar = DownloadCookieJar()

    suspend fun read(
        url: String, output: OutputStream, limit: Long, span: DownloadHls.ByteSpan? = null,
        decrypt: javax.crypto.Cipher? = null,
        sensitiveResource: Boolean = false,
        // Effective manifest URL (after redirects) that named this resource.
        // Cleartext media segments are allowed by owner decision
        // (2026-12-20); sensitive resources (AES keys) never downgrade.
        manifestUrl: String? = null,
        // Human label for error messages, e.g. "um segmento HLS".
        resourceLabel: String = "a transmissão adaptativa",
        // Media segment/init body: classify the first bytes so an HTML/JSON
        // block page served with HTTP 200 is named instead of staged as
        // media, and a gzip body is decompressed. Playlists, keys and
        // subtitles keep their own handling and never set this.
        mediaBody: Boolean = false,
    ): String {
        assembly.checkActive()
        if (sensitiveResource) DownloadHttp.validateSensitiveResourceUrl(manifestUrl ?: origin, url)
        else if (manifestUrl != null) DownloadNetworkPolicy.validateManifestResourceUrl(manifestUrl, url)
        beforeMediaBody?.invoke(true)
        val connection = DownloadHttp.connect(url, headers, span?.start ?: 0L, null,
            end = span?.end, credentialOrigin = origin,
            allowMediaHttpDowngrade = allowMediaHttpDowngrade && !sensitiveResource,
            redirectCookieProvider = effectiveDownloadCookieProvider(cookies, profileBound),
            useOkHttp = useOkHttp, browserProfileBound = profileBound, transferProxy = transferProxy, cookieJar = jobCookieJar)
        try {
            val status = connection.responseCode
            throwIfRetryableDownloadHttpStatus(status) { connection.getHeaderField("Retry-After") }
            requireAdaptiveHttpStatus(status, if (span == null) 200 else 206, resourceLabel)
            if (span != null) {
                val range = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                if (range == null || range.start != span.start || range.end != span.end)
                    throw IOException("Faixa adaptativa incorreta")
            }
            val counted = BoundedAdaptiveWireBody(connection.inputStream, span?.length)
            val decrypted = if (decrypt == null) counted else javax.crypto.CipherInputStream(counted, decrypt)
            val body = if (mediaBody) sniffHlsSegmentStream(decrypted, expectTs = false) else decrypted
            body.use { assembly.copyPart(it, output, limit, pacer, beforeMediaBody) }
            val wireBytes = counted.received
            if (wireBytes <= 0L)
                throw IOException("O servidor respondeu sem entregar nenhum dado do segmento HLS (resposta vazia)")
            if (connection.contentLengthLong >= 0 && connection.contentLengthLong != wireBytes ||
                span != null && wireBytes != span.length)
                throw IOException("Parte adaptativa incompleta")
            return connection.url.toString()
        } finally {
            connection.disconnect()
        }
    }
}
