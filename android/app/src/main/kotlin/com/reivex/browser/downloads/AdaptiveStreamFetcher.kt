package com.reivex.browser.downloads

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
) {
    suspend fun read(
        url: String, output: OutputStream, limit: Long, span: DownloadHls.ByteSpan? = null,
        decrypt: javax.crypto.Cipher? = null,
    ): String {
        assembly.checkActive()
        val connection = DownloadHttp.connect(url, headers, span?.start ?: 0L, null,
            end = span?.end, credentialOrigin = origin, allowMediaHttpDowngrade = allowMediaHttpDowngrade,
            redirectCookieProvider = effectiveDownloadCookieProvider(cookies, profileBound),
            useOkHttp = useOkHttp, browserProfileBound = profileBound)
        try {
            val status = connection.responseCode
            throwIfRetryableDownloadHttpStatus(status) { connection.getHeaderField("Retry-After") }
            if (status != if (span == null) 200 else 206)
                throw IOException("Resposta HTTP inesperada na transmissão")
            if (span != null) {
                val range = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                if (range == null || range.start != span.start || range.end != span.end)
                    throw IOException("Faixa adaptativa incorreta")
            }
            var wireBytes = 0L
            val counted = object : java.io.FilterInputStream(connection.inputStream) {
                override fun read(): Int = super.read().also { if (it >= 0) wireBytes++ }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, length).also { if (it > 0) wireBytes += it }
            }
            val body = if (decrypt == null) counted else javax.crypto.CipherInputStream(counted, decrypt)
            body.use { assembly.copyPart(it, output, limit, pacer) }
            if (connection.contentLengthLong >= 0 && connection.contentLengthLong != wireBytes ||
                span != null && wireBytes != span.length)
                throw IOException("Parte adaptativa incompleta")
            return connection.url.toString()
        } finally {
            connection.disconnect()
        }
    }
}
