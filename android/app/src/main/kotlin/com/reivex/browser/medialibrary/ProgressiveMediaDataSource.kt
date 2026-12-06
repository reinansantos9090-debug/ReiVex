package com.reivex.browser.medialibrary

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.ProgressiveByteReader
import com.reivex.browser.downloads.ProgressiveContainerDetector
import com.reivex.browser.downloads.ProgressiveDownloadSession
import com.reivex.browser.downloads.ProgressiveMediaAssessment
import com.reivex.browser.downloads.ProgressiveReadInterruptedException
import com.reivex.browser.downloads.ProgressiveReadPausedException
import com.reivex.browser.downloads.ProgressiveReadUnavailableException
import com.reivex.browser.downloads.ProgressiveReadUnsupportedException
import com.reivex.browser.downloads.ProgressiveReadWindow
import com.reivex.browser.downloads.ProgressiveTransferRegistry
import com.reivex.browser.downloads.ProgressiveUnavailableReason
import com.reivex.browser.torrent.ProgressiveTorrentRegistry
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Routes active ReiVex downloads to their committed local bytes; all other sources stay content-only. */
@UnstableApi
internal class ProgressiveMediaDataSourceFactory(private val context: Context) : DataSource.Factory {
    override fun createDataSource(): DataSource = ProgressiveAwareDataSource(context.applicationContext)
}

@UnstableApi
private class ProgressiveAwareDataSource(context: Context) : DataSource {
    private val app = context.applicationContext
    private val listeners = CopyOnWriteArrayList<TransferListener>()
    private var delegate: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        if (dataSpec.uri.scheme != "content" || dataSpec.uri.authority.isNullOrBlank())
            throw IOException("A reprodução local exige um arquivo autorizado.")
        val session = ProgressiveTransferRegistry.find(app, dataSpec.uri)
            ?: ProgressiveTorrentRegistry.find(app, dataSpec.uri)
        val selected = if (session == null) ContentDataSource(app)
        else ProgressiveLocalDataSource(app, session)
        listeners.forEach(selected::addTransferListener)
        delegate = selected
        return selected.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        requireNotNull(delegate) { "DataSource não está aberto" }.read(buffer, offset, length)

    override fun getUri(): Uri? = delegate?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders.orEmpty()

    override fun close() {
        val old = delegate
        delegate = null
        old?.close()
    }
}

@UnstableApi
private class ProgressiveLocalDataSource(
    private val context: Context,
    private val session: ProgressiveDownloadSession,
) : BaseDataSource(false) {
    private val store by lazy { DownloadStore(context) }
    private var dataSpec: DataSpec? = null
    private var reader: ProgressiveByteReader? = null
    private var position = 0L
    private var sourceGeneration = -1L
    private var bytesRemaining = C.LENGTH_UNSET.toLong()
    private var started = false
    @Volatile private var closed = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        this.dataSpec = dataSpec
        position = dataSpec.position
        val observed = session.snapshot()
        sourceGeneration = if (observed.transferState in setOf("DOWNLOADING", "VERIFYING", "SAVING"))
            session.currentGeneration() else -1L
        bytesRemaining = dataSpec.length
        started = false
        closed = false
        val item = store.get(session.key.downloadId)
        if (item?.json?.optBoolean("hls") == true || item?.json?.optBoolean("adaptiveDash") == true) {
            session.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
        }
        val total = session.currentTotal()
        if (bytesRemaining == C.LENGTH_UNSET.toLong() && total != null) {
            bytesRemaining = when {
                position < total -> total - position
                item != null && item.state in setOf("VERIFYING", "SAVING", "COMPLETE", "READY", "SAVED") -> 0L
                else -> C.LENGTH_UNSET.toLong()
            }
        }
        transferStarted(dataSpec)
        started = true
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
        if (length == 0) return 0
        if (closed) throw ProgressiveReadInterruptedException()
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        ensureContainerReady()

        val maximum = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length
            else minOf(length.toLong(), bytesRemaining).toInt()
        val available = try {
            session.awaitWindow(position, maximum, isCancelled = { closed },
                expectedGeneration = sourceGeneration.takeIf { it >= 0L })
        } catch (error: ProgressiveReadPausedException) {
            throw error
        } catch (error: ProgressiveReadUnavailableException) {
            throw error
        }
        if (available == ProgressiveReadWindow.End) return C.RESULT_END_OF_INPUT
        val count = (available as ProgressiveReadWindow.Data).length
        val opened = ensureReader()
        val read = try { opened.readAt(position, buffer, offset, count) }
        catch (error: Exception) {
            session.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE))
            throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE)
                .also { it.initCause(error) }
        }
        if (read <= 0) {
            // The file's sparse length and a provider's transient EOF never become media EOF.
            session.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE))
            throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE)
        }
        position += read
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = dataSpec?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

    override fun close() {
        closed = true
        session.wakeWaiters()
        runCatching { reader?.close() }
        reader = null
        dataSpec = null
        if (started) {
            started = false
            transferEnded()
        }
    }

    private fun ensureReader(): ProgressiveByteReader {
        reader?.let { return it }
        return try {
            session.openReader().also { reader = it }
        } catch (error: Exception) {
            session.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE))
            throw ProgressiveReadUnsupportedException(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE)
                .also { it.initCause(error) }
        }
    }

    private fun ensureContainerReady() {
        val deadline = System.nanoTime() + ProgressiveDownloadSession.READ_WAIT_LIMIT_MS * 1_000_000L
        while (true) {
            if (closed) throw ProgressiveReadInterruptedException()
            val snapshot = session.snapshot()
            if (snapshot.transferState in setOf("COMPLETE", "READY", "SAVED")) return
            when (val assessment = snapshot.assessment) {
                is ProgressiveMediaAssessment.Ready -> return
                is ProgressiveMediaAssessment.Unsupported -> when (assessment.reason) {
                    ProgressiveUnavailableReason.NOT_STARTED,
                    ProgressiveUnavailableReason.RANGE_UNSUPPORTED,
                    ProgressiveUnavailableReason.CODEC_UNCONFIRMED -> Unit
                    else -> throw ProgressiveReadUnsupportedException(assessment.reason)
                }
                is ProgressiveMediaAssessment.WaitingForIndex -> Unit
            }

            val prefixLength = snapshot.contiguousBytes.coerceAtMost(ProgressiveContainerDetector.MAX_INDEX_BYTES.toLong()).toInt()
            if (prefixLength > 0) {
                val prefix = readPrefix(ensureReader(), prefixLength)
                val assessed = ProgressiveContainerDetector.inspect(prefix, snapshot.totalBytes)
                session.setAssessment(assessed)
                when (assessed) {
                    is ProgressiveMediaAssessment.Ready -> return
                    is ProgressiveMediaAssessment.Unsupported -> throw ProgressiveReadUnsupportedException(assessed.reason)
                    is ProgressiveMediaAssessment.WaitingForIndex -> Unit
                }
            }
            if (snapshot.contiguousBytes >= ProgressiveContainerDetector.MAX_INDEX_BYTES)
                throw ProgressiveReadUnsupportedException(ProgressiveUnavailableReason.INDEX_TOO_LARGE)
            val remaining = (deadline - System.nanoTime()).coerceAtLeast(0L) / 1_000_000L
            if (remaining == 0L)
                throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.READ_TIMEOUT)
            val next = snapshot.contiguousBytes
            val waited = session.awaitWindow(next, 1, remaining, isCancelled = { closed },
                expectedGeneration = sourceGeneration.takeIf { it >= 0L })
            if (waited == ProgressiveReadWindow.End)
                throw ProgressiveReadUnsupportedException(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
        }
    }

    private fun readPrefix(source: ProgressiveByteReader, size: Int): ByteArray {
        val bytes = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = source.readAt(read.toLong(), bytes, read, size - read)
            if (count <= 0) break
            read += count
        }
        if (read != size) {
            session.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE))
            throw ProgressiveReadUnsupportedException(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE)
        }
        return bytes
    }
}

/** Catalog and player lanes can report a known missing platform decoder explicitly. */
@UnstableApi
object ProgressiveCodecSupport {
    fun hasDecoder(sampleMimeType: String?): Boolean {
        val mime = sampleMimeType?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
                !codec.isEncoder && codec.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    fun unsupportedReason(sampleMimeType: String?): ProgressiveUnavailableReason? = when {
        sampleMimeType.isNullOrBlank() -> ProgressiveUnavailableReason.CODEC_UNCONFIRMED
        hasDecoder(sampleMimeType) -> null
        else -> ProgressiveUnavailableReason.CODEC_UNAVAILABLE
    }

    /** Lets the player lane publish a typed decoder result for catalog snapshots. */
    fun updateAssessment(context: Context, uri: Uri, sampleMimeType: String?): ProgressiveUnavailableReason? {
        val reason = unsupportedReason(sampleMimeType)
        if (reason != null) {
            val app = context.applicationContext
            val session = ProgressiveTransferRegistry.find(app, uri) ?: ProgressiveTorrentRegistry.find(app, uri)
            session?.setAssessment(ProgressiveMediaAssessment.Unsupported(reason))
        }
        return reason
    }
}
