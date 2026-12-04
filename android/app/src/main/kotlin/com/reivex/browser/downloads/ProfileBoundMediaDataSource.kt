package com.reivex.browser.downloads

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

/**
 * Media3 may load a manifest and its segments from different hosts. All requests
 * go through the same validated HTTP path as the original download, including
 * same-profile cookie resolution and source-origin credential rules.
 */
@UnstableApi
internal class ProfileBoundMediaDataSource private constructor(
    private val source: String,
    private val headers: Map<String, String>,
    private val cookieProvider: DownloadCookieProvider,
    private val browserProfileBound: Boolean,
) : BaseDataSource(true) {
    private var connection: HttpURLConnection? = null
    private var input: InputStream? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.httpBody != null)
            throw IOException("Método de transferência DASH não permitido.")
        val requestedLength = dataSpec.length
        val position = dataSpec.position
        if (position < 0 || (requestedLength != C.LENGTH_UNSET.toLong() &&
                (requestedLength <= 0 || position > Long.MAX_VALUE - (requestedLength - 1L))))
            throw IOException("Faixa DASH inválida.")
        val requestedEnd = if (requestedLength == C.LENGTH_UNSET.toLong()) null else position + (requestedLength - 1L)
        val range = if (requestedEnd != null || position > 0) "bytes=${position}-${requestedEnd ?: ""}" else null
        transferInitializing(dataSpec)
        try {
            val opened = DownloadHttp.connect(
                dataSpec.uri.toString(), headers, 0L, null, credentialOrigin = source,
                probeRange = range, redirectCookieProvider = cookieProvider, browserProfileBound = browserProfileBound,
            ).also { connection = it }
            val status = opened.responseCode
            val declared = opened.getHeaderFieldLong("Content-Length", -1L)
            val available = when (status) {
                200 -> {
                    if (position > 0) throw IOException("O servidor DASH ignorou a faixa solicitada.")
                    declared
                }
                206 -> {
                    val received = DownloadHttp.range(opened.getHeaderField("Content-Range"))
                        ?: throw IOException("O servidor DASH não confirmou a faixa.")
                    if (received.start != position || (requestedEnd != null && received.end > requestedEnd))
                        throw IOException("O servidor DASH respondeu uma faixa diferente.")
                    (received.end - received.start + 1).also {
                        if (declared >= 0L && declared != it) throw IOException("Comprimento DASH inconsistente.")
                    }
                }
                else -> throw IOException("O servidor DASH respondeu HTTP $status.")
            }
            if (requestedLength >= 0L && available >= 0L && requestedLength > available)
                throw EOFException("O servidor DASH enviou menos bytes que o solicitado.")
            remaining = if (requestedLength >= 0L) requestedLength else available
            input = opened.inputStream
            started = true
            transferStarted(dataSpec)
            return remaining
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: throw IOException("Fonte DASH fechada.")
        val allowed = if (remaining >= 0L) minOf(length.toLong(), remaining).toInt() else length
        val count = stream.read(buffer, offset, allowed)
        if (count < 0) {
            if (remaining > 0L) throw EOFException("Fonte DASH incompleta.")
            return C.RESULT_END_OF_INPUT
        }
        if (count > 0) {
            if (remaining >= 0L) remaining -= count
            bytesTransferred(count)
        }
        return count
    }

    override fun getUri(): Uri? = connection?.url?.let { Uri.parse(it.toExternalForm()) }
    override fun getResponseHeaders(): Map<String, List<String>> =
        connection?.headerFields?.filterKeys { it != null }.orEmpty()

    override fun close() {
        val stream = input
        input = null
        runCatching { stream?.close() }
        connection?.disconnect()
        connection = null
        if (started) {
            started = false
            transferEnded()
        }
    }

    companion object {
        fun factory(source: String, headers: Map<String, String>, cookieProvider: DownloadCookieProvider?,
            browserProfileBound: Boolean): DataSource.Factory {
            val cookies = cookieProvider ?: if (browserProfileBound) throw DownloadSessionUnavailableException()
                else DownloadSessionHeaders::cookieForTarget
            return DataSource.Factory { ProfileBoundMediaDataSource(source, headers, cookies, browserProfileBound) }
        }
    }
}
