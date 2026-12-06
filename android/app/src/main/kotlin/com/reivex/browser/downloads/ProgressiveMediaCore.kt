package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

/** Stable identity shared by the download catalog and the local media player. */
data class ProgressiveMediaKey(val downloadId: String, val episodeId: Long) {
    init {
        require(downloadId.matches(Regex("[a-f0-9-]{36}")))
        require(episodeId >= 0L)
    }
}

/** A half-open byte interval. The end is exclusive, as it is in Media3 DataSpec. */
data class ProgressiveByteRange(val start: Long, val endExclusive: Long) {
    init { require(start >= 0L && endExclusive > start) }
    val size: Long get() = endExclusive - start
    operator fun contains(offset: Long): Boolean = offset >= start && offset < endExclusive
}

/** Immutable, normalized set of bytes that have been written and synced. */
internal class ProgressiveRangeSet private constructor(private val values: List<ProgressiveByteRange>) {
    constructor() : this(emptyList())

    val ranges: List<ProgressiveByteRange> get() = values
    val availableBytes: Long get() = values.sumOf { it.size }
    val contiguousPrefix: Long get() = values.firstOrNull()?.takeIf { it.start == 0L }?.endExclusive ?: 0L

    fun rangeAt(offset: Long): ProgressiveByteRange? = values.firstOrNull { offset in it }
    fun covers(range: ProgressiveByteRange): Boolean = range.start >= 0L &&
        values.any { it.start <= range.start && it.endExclusive >= range.endExclusive }

    fun add(range: ProgressiveByteRange): ProgressiveRangeSet {
        val merged = ArrayList<ProgressiveByteRange>(values.size + 1)
        var start = range.start
        var end = range.endExclusive
        var inserted = false
        for (current in values) {
            when {
                current.endExclusive < start -> merged += current
                end < current.start -> {
                    if (!inserted) {
                        merged += ProgressiveByteRange(start, end)
                        inserted = true
                    }
                    merged += current
                }
                else -> {
                    start = minOf(start, current.start)
                    end = maxOf(end, current.endExclusive)
                }
            }
        }
        if (!inserted) merged += ProgressiveByteRange(start, end)
        return ProgressiveRangeSet(merged)
    }

    /** Returns the first uncovered interval at or after [from], capped at [maximumBytes]. */
    fun firstGap(from: Long, total: Long, maximumBytes: Long): ProgressiveByteRange? {
        if (from < 0L || total <= from || maximumBytes <= 0L) return null
        var cursor = from
        for (range in values) {
            if (range.endExclusive <= cursor) continue
            if (range.start > cursor) return ProgressiveByteRange(
                cursor, minOf(total, range.start, safeAdd(cursor, maximumBytes)),
            )
            cursor = maxOf(cursor, range.endExclusive)
            if (cursor >= total) return null
        }
        if (cursor >= total) return null
        return ProgressiveByteRange(cursor, minOf(total, safeAdd(cursor, maximumBytes)))
    }

    fun isComplete(total: Long): Boolean = total >= 0L && contiguousPrefix >= total

    companion object {
        private fun safeAdd(left: Long, right: Long): Long =
            if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right
    }
}

enum class ProgressiveMediaKind { ISO_BMFF_FAST_START, MATROSKA_STREAM, MPEG_TRANSPORT_STREAM }

enum class ProgressiveUnavailableReason {
    NOT_STARTED,
    RANGE_UNSUPPORTED,
    ADAPTIVE_MANIFEST,
    CONTAINER_UNSUPPORTED,
    INDEX_NOT_AT_START,
    INDEX_TOO_LARGE,
    PROVIDER_NOT_SEEKABLE,
    CODEC_UNCONFIRMED,
    CODEC_UNAVAILABLE,
    PAUSED,
    CANCELLED,
    FAILED,
    READ_TIMEOUT,
}

sealed interface ProgressiveMediaAssessment {
    data class Ready(val kind: ProgressiveMediaKind) : ProgressiveMediaAssessment
    data class WaitingForIndex(val committedPrefix: Long) : ProgressiveMediaAssessment
    data class Unsupported(val reason: ProgressiveUnavailableReason) : ProgressiveMediaAssessment
}

/** Current committed availability and support information for one episode/download pair. */
data class ProgressiveMediaSnapshot(
    val key: ProgressiveMediaKey,
    val uri: Uri,
    val committedBytes: Long,
    val contiguousBytes: Long,
    val totalBytes: Long?,
    val availableRanges: List<ProgressiveByteRange>,
    val transferState: String,
    val canRequestRanges: Boolean,
    val assessment: ProgressiveMediaAssessment,
)

data class ProgressiveMediaHandle(val key: ProgressiveMediaKey, val uri: Uri)

/** The worker-facing progressive transfer session; the media source never owns a network socket. */
internal class ProgressiveDownloadSession(
    val key: ProgressiveMediaKey,
    val uri: Uri,
    private val refreshObserved: () -> ProgressiveObservedState,
    private val readerFactory: () -> ProgressiveByteReader,
) {
    private val monitor = java.lang.Object()
    private var generation = -1L
    private var availabilityRevision = 0L
    private var ranges = ProgressiveRangeSet()
    private val reserved = mutableListOf<ProgressiveByteRange>()
    private val urgent = ArrayDeque<ProgressiveByteRange>()
    internal val urgentSignals = Channel<Unit>(Channel.CONFLATED)
    private var totalBytes: Long? = null
    private var canRequestRanges = false
    private var assessment: ProgressiveMediaAssessment =
        ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED)

    fun reset(generation: Long) = synchronized(monitor) {
        this.generation = generation
        availabilityRevision++
        ranges = ProgressiveRangeSet()
        reserved.clear()
        urgent.clear()
        totalBytes = null
        canRequestRanges = false
        assessment = ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED)
        monitor.notifyAll()
    }

    fun bind(generation: Long) = synchronized(monitor) {
        if (this.generation != generation) {
            this.generation = generation
            availabilityRevision++
            ranges = ProgressiveRangeSet()
            reserved.clear()
            urgent.clear()
            totalBytes = null
            canRequestRanges = false
            assessment = ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED)
        }
        monitor.notifyAll()
    }

    fun configure(generation: Long, total: Long?, rangeSafe: Boolean, initialCommittedPrefix: Long = 0L) =
        synchronized(monitor) {
            if (this.generation != generation) {
                this.generation = generation
                availabilityRevision++
                ranges = ProgressiveRangeSet()
                reserved.clear()
                urgent.clear()
                assessment = ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED)
            }
            totalBytes = total?.takeIf { it > 0L }
            canRequestRanges = rangeSafe
            if (initialCommittedPrefix > 0L) {
                val cap = totalBytes?.let { minOf(it, initialCommittedPrefix) } ?: initialCommittedPrefix
                ranges = ranges.add(ProgressiveByteRange(0L, cap))
            }
            monitor.notifyAll()
        }

    /** Publish only after the writer has synced the bytes to the backing provider. */
    fun publishCommitted(range: ProgressiveByteRange, total: Long? = totalBytes) = synchronized(monitor) {
        ranges = ranges.add(range)
        totalBytes = total?.takeIf { it > 0L } ?: totalBytes
        reserved.removeAll { it.start < range.endExclusive && range.start < it.endExclusive }
        urgent.removeAll { it.start < range.endExclusive && range.start < it.endExclusive }
        monitor.notifyAll()
    }

    fun setAssessment(value: ProgressiveMediaAssessment) = synchronized(monitor) {
        assessment = value
        monitor.notifyAll()
    }

    /** Recover a durable contiguous prefix only when no worker has bound this live session. */
    fun restorePersistedPrefix(generation: Long, fileSize: Long, persistedBytes: Long, total: Long?) =
        synchronized(monitor) {
            if (this.generation >= 0L || generation < 0L || fileSize <= 0L || persistedBytes <= 0L)
                return@synchronized
            val prefix = minOf(fileSize, persistedBytes, total?.takeIf { it > 0L } ?: Long.MAX_VALUE)
            if (prefix <= 0L) return@synchronized
            this.generation = generation
            availabilityRevision++
            totalBytes = total?.takeIf { it > 0L }
            ranges = ranges.add(ProgressiveByteRange(0L, prefix))
            canRequestRanges = false
            assessment = ProgressiveMediaAssessment.WaitingForIndex(prefix)
            monitor.notifyAll()
        }

    /** Called before a writer can truncate away bytes previously offered to a reader. */
    fun invalidateAbove(length: Long, preparingRetry: Boolean = false) = synchronized(monitor) {
        require(length >= 0L)
        if (ranges.ranges.any { it.endExclusive > length }) {
            availabilityRevision++
            ranges = ranges.ranges.fold(ProgressiveRangeSet()) { keep, range ->
                if (range.start >= length) keep
                else keep.add(ProgressiveByteRange(range.start, minOf(range.endExclusive, length)))
            }
            if (ranges.contiguousPrefix == 0L)
                assessment = ProgressiveMediaAssessment.WaitingForIndex(0L)
        }
        if (preparingRetry) canRequestRanges = false
        reserved.clear()
        urgent.clear()
        monitor.notifyAll()
    }

    fun currentAvailabilityRevision(): Long = synchronized(monitor) { availabilityRevision }

    private fun isWindowCurrentLocked(offset: Long, window: ProgressiveReadWindow.Data): Boolean =
        window.revision == availabilityRevision && window.length > 0 && offset >= 0L &&
            ranges.rangeAt(offset)?.let { it.endExclusive - offset >= window.length.toLong() } == true

    fun isWindowCurrent(offset: Long, window: ProgressiveReadWindow.Data): Boolean =
        synchronized(monitor) { isWindowCurrentLocked(offset, window) }

    fun setAssessmentIfWindowCurrent(
        offset: Long, window: ProgressiveReadWindow.Data, value: ProgressiveMediaAssessment,
    ): Boolean = synchronized(monitor) {
        if (!isWindowCurrentLocked(offset, window)) return@synchronized false
        assessment = value
        monitor.notifyAll()
        true
    }

    fun wakeWaiters() = synchronized(monitor) { monitor.notifyAll() }

    fun committedRanges(): List<ProgressiveByteRange> = synchronized(monitor) { ranges.ranges.toList() }
    fun contiguousBytes(): Long = synchronized(monitor) { ranges.contiguousPrefix }
    fun committedBytes(): Long = synchronized(monitor) { ranges.availableBytes }
    fun currentTotal(): Long? = synchronized(monitor) { totalBytes }
    fun currentGeneration(): Long = synchronized(monitor) { generation }
    fun canRequestRanges(): Boolean = synchronized(monitor) { canRequestRanges }

    /** Called by the transfer loop. Urgent seek requests precede the next sequential gap. */
    fun reserveNext(total: Long, blockBytes: Long): ProgressiveByteRange? = synchronized(monitor) {
        reserveUrgentLocked(blockBytes)?.let { return@synchronized it }
        reserveSequentialLocked(total, blockBytes)
    }

    fun reserveUrgent(blockBytes: Long): ProgressiveByteRange? = synchronized(monitor) {
        reserveUrgentLocked(blockBytes)
    }

    fun reserveSequential(total: Long, blockBytes: Long): ProgressiveByteRange? = synchronized(monitor) {
        reserveSequentialLocked(total, blockBytes)
    }

    fun isComplete(total: Long): Boolean = synchronized(monitor) { ranges.isComplete(total) }

    fun openReader(): ProgressiveByteReader = readerFactory()

    fun replaceVerifiedRanges(committed: List<ProgressiveByteRange>, total: Long) = synchronized(monitor) {
        val updated = committed.fold(ProgressiveRangeSet()) { current, range -> current.add(range) }
        if (ranges.ranges.any { previous ->
                updated.rangeAt(previous.start)?.let { it.endExclusive >= previous.endExclusive } != true
            }) {
            availabilityRevision++
            if (updated.contiguousPrefix == 0L) assessment = ProgressiveMediaAssessment.WaitingForIndex(0L)
        }
        ranges = updated
        totalBytes = total.takeIf { it > 0L }
        reserved.removeAll { pending -> ranges.ranges.any { it.start < pending.endExclusive && pending.start < it.endExclusive } }
        urgent.removeAll { pending -> ranges.ranges.any { it.start < pending.endExclusive && pending.start < it.endExclusive } }
        monitor.notifyAll()
    }

    fun takeUrgentRequests(limit: Int = 8): List<ProgressiveByteRange> = synchronized(monitor) {
        buildList {
            repeat(limit.coerceIn(1, 32)) {
                val next = urgent.pollFirst() ?: return@repeat
                reserved += next
                add(next)
            }
        }
    }

    private fun reserveUrgentLocked(blockBytes: Long): ProgressiveByteRange? {
        while (urgent.isNotEmpty()) {
            val requested = urgent.removeFirst()
            val missing = firstMissing(requested, blockBytes)
            if (missing != null) {
                reserved += missing
                return missing
            }
        }
        return null
    }

    private fun reserveSequentialLocked(total: Long, blockBytes: Long): ProgressiveByteRange? {
        var cursor = 0L
        while (cursor < total) {
            val next = ranges.firstGap(cursor, total, blockBytes)
            if (next == null) return null
            val clipped = subtractReservations(next)
            if (clipped != null) {
                reserved += clipped
                return clipped
            }
            val containing = reserved.firstOrNull { cursor in it }
            cursor = containing?.endExclusive ?: next.endExclusive
        }
        return null
    }

    fun release(range: ProgressiveByteRange) = synchronized(monitor) {
        reserved.remove(range)
        monitor.notifyAll()
    }

    fun requestUrgent(offset: Long, requestedBytes: Int = 512 * 1024) = synchronized(monitor) {
        if (!canRequestRanges || offset < 0L) return@synchronized
        val total = totalBytes ?: return@synchronized
        if (offset >= total || ranges.rangeAt(offset) != null || reserved.any { offset in it }) return@synchronized
        val length = requestedBytes.coerceIn(1, 1024 * 1024).toLong()
        val desired = ProgressiveByteRange(offset, minOf(total, safeAdd(offset, length)))
        val missing = firstMissing(desired, desired.size) ?: return@synchronized
        if (urgent.none { it.start < missing.endExclusive && missing.start < it.endExclusive }) {
            urgent.addLast(missing)
            urgentSignals.trySend(Unit)
            monitor.notifyAll()
        }
    }

    /** Waits for bytes, returns EOF only after the transfer has reached a successful terminal state. */
    fun awaitWindow(
        offset: Long,
        maximumBytes: Int,
        timeoutMillis: Long = READ_WAIT_LIMIT_MS,
        isCancelled: () -> Boolean,
        pollMillis: Long = READ_POLL_MS,
        expectedGeneration: Long? = null,
    ): ProgressiveReadWindow {
        require(offset >= 0L && maximumBytes >= 0 && timeoutMillis >= 0L && pollMillis > 0L)
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val requiredGeneration = expectedGeneration ?: -1L
        while (true) {
            if (isCancelled()) throw ProgressiveReadInterruptedException()
            val observed = refreshObserved()
            synchronized(monitor) {
                if (requiredGeneration >= 0L && observed.generation >= 0L && observed.generation != requiredGeneration)
                    throw ProgressiveReadInterruptedException("Download reiniciado durante a reprodução")
                val currentTotal = totalBytes ?: observed.totalBytes
                if (observed.state == "CANCELLED")
                    throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.CANCELLED)
                if (observed.state in setOf("ERROR", "CORRUPT"))
                    throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.FAILED)
                val available = ranges.rangeAt(offset)
                if (available != null) return ProgressiveReadWindow.Data(
                    minOf(maximumBytes.toLong(), available.endExclusive - offset).toInt(),
                    availabilityRevision,
                )
                if (observed.state == "PAUSED")
                    throw ProgressiveReadPausedException()
                if (isSuccessfulTerminal(observed.state) && currentTotal != null && offset >= currentTotal)
                    return ProgressiveReadWindow.End
                if (offset < 0L || (currentTotal != null && offset > currentTotal))
                    throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.FAILED)
                if (currentTotal != null && offset < currentTotal) requestUrgent(offset)
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0L)
                    throw ProgressiveReadUnavailableException(ProgressiveUnavailableReason.READ_TIMEOUT)
                val waitNanos = minOf(remainingNanos, pollMillis * 1_000_000L)
                val millis = waitNanos / 1_000_000L
                val nanos = (waitNanos % 1_000_000L).toInt()
                monitor.wait(millis, nanos)
            }
        }
    }

    fun snapshot(): ProgressiveMediaSnapshot {
        val observed = refreshObserved()
        return synchronized(monitor) {
            ProgressiveMediaSnapshot(
                key, uri, ranges.availableBytes, ranges.contiguousPrefix,
                totalBytes ?: observed.totalBytes, ranges.ranges.toList(), observed.state,
                canRequestRanges, assessment,
            )
        }
    }

    private fun refreshObserved(): ProgressiveObservedState = try { refreshObserved.invoke() }
    catch (_: Exception) { ProgressiveObservedState("ERROR", -1L, null) }

    private fun firstMissing(requested: ProgressiveByteRange, maxBytes: Long): ProgressiveByteRange? {
        var start = requested.start
        val occupied = (ranges.ranges + reserved)
            .filter { it.start < requested.endExclusive && it.endExclusive > requested.start }
            .sortedBy { it.start }
        for (interval in occupied) {
            if (interval.endExclusive <= start) continue
            if (interval.start > start) return ProgressiveByteRange(
                start, minOf(requested.endExclusive, interval.start, safeAdd(start, maxBytes)),
            )
            start = maxOf(start, interval.endExclusive)
            if (start >= requested.endExclusive) return null
        }
        if (start >= requested.endExclusive) return null
        return ProgressiveByteRange(start, minOf(requested.endExclusive, safeAdd(start, maxBytes)))
    }

    private fun subtractReservations(range: ProgressiveByteRange): ProgressiveByteRange? {
        var cursor = range.start
        for (overlap in reserved.asSequence()
                .filter { it.start < range.endExclusive && range.start < it.endExclusive }
                .sortedBy { it.start }) {
            if (overlap.endExclusive <= cursor) continue
            if (overlap.start > cursor) return ProgressiveByteRange(cursor, minOf(overlap.start, range.endExclusive))
            cursor = maxOf(cursor, overlap.endExclusive)
            if (cursor >= range.endExclusive) return null
        }
        return if (cursor < range.endExclusive) ProgressiveByteRange(cursor, range.endExclusive) else null
    }

    private fun isSuccessfulTerminal(state: String): Boolean = state in setOf("VERIFYING", "SAVING", "COMPLETE", "READY", "SAVED")

    companion object {
        const val READ_WAIT_LIMIT_MS = 30_000L
        const val READ_POLL_MS = 250L
        private fun safeAdd(left: Long, right: Long): Long =
            if (left > Long.MAX_VALUE - right) Long.MAX_VALUE else left + right
    }
}

internal data class ProgressiveObservedState(val state: String, val generation: Long, val totalBytes: Long?)
internal interface ProgressiveByteReader : Closeable {
    fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int
}
internal sealed interface ProgressiveReadWindow {
    data class Data(val length: Int, val revision: Long = 0L) : ProgressiveReadWindow
    data object End : ProgressiveReadWindow
}
internal class ProgressiveReadPausedException : IOException("Download pausado")
internal class ProgressiveReadInterruptedException(message: String = "Leitura progressiva interrompida") : IOException(message)
internal class ProgressiveReadUnavailableException(val reason: ProgressiveUnavailableReason) : IOException(reason.name)
internal class ProgressiveReadUnsupportedException(val reason: ProgressiveUnavailableReason) : IOException(reason.name)

/** Provides the typed bridge from an existing virtual download URI to a live local source. */
object ProgressiveMediaContract {
    fun handle(item: DownloadItem): ProgressiveMediaHandle = ProgressiveMediaHandle(
        ProgressiveMediaKey(item.id, item.json.optLong("episodeId").coerceAtLeast(0L)),
        item.virtualUri,
    )

    /** Simple local video file list for catalog and player lanes. */
    fun files(items: Iterable<DownloadItem>): List<ProgressiveMediaHandle> =
        items.asSequence().filter(::isProgressiveMediaCandidate).map(::handle).toList()

    /** Current validated availability for one catalog row; this does not open its byte reader. */
    fun snapshot(context: Context, item: DownloadItem): ProgressiveMediaSnapshot {
        require(isProgressiveMediaCandidate(item))
        return ProgressiveTransferRegistry.forDownload(context.applicationContext, item).snapshot()
    }

    /** One bounded local read for list readiness; never requests or downloads bytes. */
    fun assess(context: Context, item: DownloadItem): ProgressiveMediaSnapshot {
        require(isProgressiveMediaCandidate(item))
        val session = ProgressiveTransferRegistry.forDownload(context.applicationContext, item)
        ProgressiveTransferRegistry.restoreSavedPrefix(context.applicationContext, item, session)
        return assessAvailablePrefix(session)
    }
}

internal fun assessAvailablePrefix(session: ProgressiveDownloadSession): ProgressiveMediaSnapshot {
    val observedRevision = session.currentAvailabilityRevision()
    val before = session.snapshot()
    if (before.contiguousBytes <= 0L) {
        val assessment = if (before.transferState in setOf("QUEUED", "PENDING", "IDLE", "ERROR"))
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED)
        else ProgressiveMediaAssessment.WaitingForIndex(0L)
        return before.copy(assessment = assessment)
    }
    val readLength = minOf(before.contiguousBytes, ProgressiveContainerDetector.MAX_INDEX_BYTES.toLong()).toInt()
    return try {
        val bytes = ByteArray(readLength)
        session.openReader().use { reader ->
            var count = 0
            while (count < readLength) {
                val n = reader.readAt(count.toLong(), bytes, count, readLength - count)
                if (n <= 0) break
                count += n
            }
            val window = ProgressiveReadWindow.Data(readLength, observedRevision)
            val assessment = if (count == readLength && session.isWindowCurrent(0L, window))
                ProgressiveContainerDetector.inspect(bytes, before.totalBytes)
            else ProgressiveMediaAssessment.WaitingForIndex(session.contiguousBytes())
            before.copy(assessment = assessment)
        }
    } catch (error: Exception) {
        val assessment = when (val readFailure = progressiveReadFailure(error)) {
            is ProgressiveReadUnsupportedException -> ProgressiveMediaAssessment.Unsupported(readFailure.reason)
            is ProgressiveReadInterruptedException, is ProgressiveReaderStaleException ->
                ProgressiveMediaAssessment.WaitingForIndex(session.contiguousBytes())
            else -> ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.FAILED)
        }
        before.copy(assessment = assessment)
    }
}

internal fun JSONObject.putProgressiveCheckpoint(session: ProgressiveDownloadSession): JSONObject {
    val encoded = JSONArray()
    val inspectedGeneration = session.currentGeneration()
    session.committedRanges().forEach { range ->
        encoded.put(JSONObject().put("start", range.start).put("end", range.endExclusive))
    }
    if (inspectedGeneration >= 0 && inspectedGeneration == session.currentGeneration()) {
        put("progressiveRangesGeneration", inspectedGeneration)
    } else remove("progressiveRangesGeneration")
    return put("episodeCommittedBytes", session.committedBytes())
        .put("progressiveRanges", encoded)
}

/** Process-local transfer registry. The durable source of truth remains DownloadStore plus fsynced bytes. */
internal object ProgressiveTransferRegistry {
    private val sessions = ConcurrentHashMap<ProgressiveMediaKey, ProgressiveDownloadSession>()

    fun forDownload(context: Context, item: DownloadItem): ProgressiveDownloadSession {
        val key = ProgressiveMediaKey(item.id, item.json.optLong("episodeId").coerceAtLeast(0L))
        return sessions.computeIfAbsent(key) {
            val store = DownloadStore(context.applicationContext)
            ProgressiveDownloadSession(
                key, item.virtualUri,
                refreshObserved = {
                    val current = store.get(key.downloadId)
                    if (current == null) ProgressiveObservedState("CANCELLED", -1L, null)
                    else ProgressiveObservedState(current.state, current.generation,
                        current.total.takeIf { it > 0L })
                },
                readerFactory = {
                    val current = store.get(key.downloadId)
                    val output = current?.output?.takeIf { current.state == "COMPLETE" && it.isNotBlank() }
                    if (output != null) openPublishedDownload(context.applicationContext, Uri.parse(output))
                    else DownloadTransferFile(context.applicationContext, store, key.downloadId).openReader()
                },
            )
        }
    }

    /** Called on the reader path, never by rendering or scrolling the library. */
    fun restoreSavedPrefix(context: Context, item: DownloadItem, session: ProgressiveDownloadSession) {
        fun eligible(current: DownloadItem) = current.state in setOf("QUEUED", "WAITING", "PAUSED") &&
            current.bytes > 0L && isProgressiveMediaCandidate(current) &&
            !current.json.optBoolean("restart") && !current.json.optBoolean("transferCleanupPending") &&
            !current.json.optBoolean("hls") && !current.json.optBoolean("adaptiveDash") &&
            !current.json.optBoolean(DOWNLOAD_WEBDAV_SOURCE)
        if (session.currentGeneration() >= 0L || !eligible(item)) return
        val store = DownloadStore(context)
        val size = runCatching { DownloadTransferFile(context, store, item.id).openReader().use { it.length() } }
            .getOrNull() ?: return
        val current = store.get(item.id) ?: return
        if (!eligible(current) || current.generation != item.generation ||
            current.json.optString("signature") != item.json.optString("signature") ||
            current.json.optString("transferUri") != item.json.optString("transferUri") ||
            current.json.optString("destination") != item.json.optString("destination")) return
        session.restorePersistedPrefix(current.generation, size, minOf(item.bytes, current.bytes),
            current.total.takeIf { it > 0L })
    }

    fun register(session: ProgressiveDownloadSession) { sessions[session.key] = session }

    fun find(context: Context, uri: Uri): ProgressiveDownloadSession? {
        if (uri.authority != context.packageName + ".downloads" || uri.pathSegments.firstOrNull() == "completed") return null
        val id = uri.pathSegments.firstOrNull()?.takeIf { it.matches(Regex("[a-f0-9-]{36}")) } ?: return null
        val item = DownloadStore(context.applicationContext).get(id) ?: return null
        if (item.state in setOf("CANCELLED", "CORRUPT")) return null
        if (!isProgressiveMediaCandidate(item)) return null
        val session = forDownload(context, item)
        if (item.state == "COMPLETE" && item.bytes > 0L) {
            session.bind(item.generation)
            session.replaceVerifiedRanges(listOf(ProgressiveByteRange(0L, item.bytes)), item.bytes)
        } else restoreSavedPrefix(context.applicationContext, item, session)
        return session
    }

    fun remove(session: ProgressiveDownloadSession) { sessions.remove(session.key, session) }
}

private fun openPublishedDownload(context: Context, uri: Uri): ProgressiveByteReader {
    if (uri.scheme == "file") {
        val random = java.io.RandomAccessFile(uri.path ?: throw IOException("Missing file path"), "r")
        return object : ProgressiveByteReader {
            override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int =
                random.channel.read(java.nio.ByteBuffer.wrap(bytes, offset, length), position)
            override fun close() = random.close()
        }
    }
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw IOException("Published download is unavailable")
    val input = java.io.FileInputStream(descriptor.fileDescriptor)
    return object : ProgressiveByteReader {
        override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int =
            input.channel.read(java.nio.ByteBuffer.wrap(bytes, offset, length), position)
        override fun close() { runCatching { input.close() }; descriptor.close() }
    }
}

internal fun isProgressiveMediaCandidate(item: DownloadItem): Boolean =
    !item.json.blocksVerifiedMetalinkPartialAccess() &&
        !(item.json.hasReviewedRemoteMarker() && item.state != "COMPLETE") &&
        isProgressiveMediaName(item.name, item.mime)

internal fun isProgressiveMediaName(name: String, mime: String = ""): Boolean {
    val extension = name.substringAfterLast('.', "").lowercase()
    return mime.substringBefore(';').startsWith("video/", true) ||
        extension in setOf("mp4", "m4v", "mov", "ts", "m2ts", "mts", "mkv", "webm", "avi", "mpeg", "mpg", "3gp", "flv", "wmv")
}
