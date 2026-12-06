package com.reivex.browser.downloads

import java.util.UUID

/**
 * Bounded process-local HTTP body telemetry. No request metadata is retained. The caller opens an
 * attempt only after claiming a task, marks measured body intervals, and finishes it on every exit.
 * The caller drives sampling (no background work is started here).
 */
internal class DownloadHttpTransferHistory(
    private val elapsedMillis: () -> Long,
    private val maxTransfers: Int = 32,
    private val maxSamples: Int = 60,
    private val retentionMillis: Long = 5 * 60 * 1_000L,
) {
    init {
        require(maxTransfers in 1..256 && maxSamples in 1..600 && retentionMillis > 0L)
    }

    data class Sample(
        val startElapsedMillis: Long,
        val endElapsedMillis: Long,
        val bytes: Long?,
    ) {
        /** Null is unmeasured. Zero is a measured interval in which no body bytes were read. */
        val bytesPerSecond: Long? get() =
            bytes?.let { (it.toDouble() * 1_000 / (endElapsedMillis - startElapsedMillis)).toLong() }
    }

    data class Snapshot(
        val generation: Long,
        val samples: List<Sample>,
        val receivedBytes: Long,
        val active: Boolean,
    )

    // Registry operations are infrequent. Reading body bytes only locks that attempt, never this
    // registry or another simultaneous download. Entry identity serves as an opaque attempt nonce.
    private val entries = LinkedHashMap<UUID, Entry>()

    @Synchronized
    fun start(transferId: UUID, generation: Long): Attempt? {
        require(generation >= 0L)
        val now = clock()
        prune(now)
        val previous = entries[transferId]
        if (previous != null && previous.generation > generation) return null
        if (previous == null && entries.size >= maxTransfers) {
            val oldest = entries.entries
                .mapNotNull { (id, entry) -> entry.finishedAt()?.let { id to it } }
                .minByOrNull { it.second } ?: return null
            entries.remove(oldest.first)
        }
        previous?.retire(elapsedMillis)
        val entry = Entry(generation, now, maxSamples)
        entries[transferId] = entry
        return Attempt(entry, elapsedMillis)
    }

    @Synchronized
    fun snapshot(transferId: UUID, generation: Long): Snapshot? {
        prune(clock())
        return entries[transferId]?.takeIf { it.generation == generation }?.snapshot()
    }

    /** Call on the existing tick; no allocation or scan is needed from a body read. */
    @Synchronized
    fun sampleActive() {
        val now = clock()
        prune(now)
        entries.values.forEach { it.sample(elapsedMillis) }
    }

    private fun prune(now: Long) {
        entries.entries.removeAll { (_, entry) ->
            entry.finishedAt()?.let { now >= it && now - it >= retentionMillis } == true
        }
    }

    private fun clock(): Long = elapsedMillis().coerceAtLeast(0L)

    class Attempt internal constructor(private val entry: Entry, private val elapsedMillis: () -> Long) :
        AutoCloseable {
        /** Marks a body-receive phase, not DNS, permit waiting, retries, or verification. */
        fun setMeasuring(measuring: Boolean) = entry.setMeasuring(measuring, elapsedMillis)
        /** Feed only payload bytes actually returned by the body read. */
        fun record(bytes: Int) = entry.record(bytes)
        /** First positive parallel read opens the measured interval and counts atomically. */
        fun recordAndStartMeasuring(bytes: Int) = entry.recordAndStartMeasuring(bytes, elapsedMillis)
        /** Freeze this attempt before persisting failure metadata; never read the registry. */
        fun finishAndReadReceivedBytes(expectedGeneration: Long): Long? =
            if (entry.generation == expectedGeneration) entry.finishAndReadReceivedBytes(elapsedMillis) else null

        override fun close() = entry.finish(elapsedMillis)
    }

    internal class Entry(val generation: Long, initialTime: Long, private val maxSamples: Int) {
        private val samples = ArrayDeque<Sample>()
        private var since = initialTime
        private var measured = false
        private var bucketBytes = 0L
        private var totalBytes = 0L
        private var closedAt: Long? = null

        @Synchronized fun record(bytes: Int) {
            if (!measured || closedAt != null || bytes <= 0) return
            addBytes(bytes)
        }

        @Synchronized fun recordAndStartMeasuring(bytes: Int, clock: () -> Long) {
            if (closedAt != null || bytes <= 0) return
            if (!measured) changeMeasuring(true, clock())
            addBytes(bytes)
        }

        private fun addBytes(bytes: Int) {
            bucketBytes += bytes.toLong().coerceAtMost(Long.MAX_VALUE - bucketBytes)
            totalBytes += bytes.toLong().coerceAtMost(Long.MAX_VALUE - totalBytes)
        }

        @Synchronized fun setMeasuring(value: Boolean, clock: () -> Long) {
            if (closedAt != null || value == measured) return
            changeMeasuring(value, clock())
        }

        private fun changeMeasuring(value: Boolean, now: Long) {
            emit(now)
            // No rate is calculable for a zero-duration interval. Its bytes still count in totals.
            bucketBytes = 0
            measured = value
        }

        @Synchronized fun sample(clock: () -> Long) {
            if (closedAt == null) emit(clock())
        }

        @Synchronized fun finish(clock: () -> Long) {
            if (closedAt != null) return
            emit(clock())
            closedAt = since
        }

        @Synchronized fun finishAndReadReceivedBytes(clock: () -> Long): Long? {
            finish(clock)
            return totalBytes.takeIf { it > 0L }
        }

        @Synchronized fun retire(clock: () -> Long) {
            finish(clock)
            samples.clear()
        }

        @Synchronized fun finishedAt(): Long? = closedAt

        @Synchronized fun snapshot(): Snapshot =
            Snapshot(generation, samples.toList(), totalBytes, closedAt == null)

        private fun emit(now: Long) {
            if (now <= since) return
            if (samples.size >= maxSamples) samples.removeFirst()
            samples.addLast(Sample(since, now, bucketBytes.takeIf { measured }))
            bucketBytes = 0
            since = now
        }
    }
}
