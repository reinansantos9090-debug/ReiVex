package com.reivex.browser.downloads

/**
 * A screen-scoped, bounded series of values already published by the downloads UI.
 * Null rates mean unknown or a discontinuity; zero is a real measured zero.
 */
internal data class TransferSpeedPoint(
    val elapsedRealtimeMs: Long,
    val bytesPerSecond: Long?,
)

internal data class TransferSpeedSummary(
    val samples: Int,
    val averageBytesPerSecond: Long,
    val peakBytesPerSecond: Long,
)

internal fun summarizeTransferSpeed(points: List<TransferSpeedPoint>): TransferSpeedSummary? {
    var count = 0
    var mean = 0.0
    var peak = 0L
    for (point in points) {
        val rate = point.bytesPerSecond?.takeIf { it >= 0L } ?: continue
        count++
        // Incremental arithmetic mean avoids overflowing an integer sum.
        mean += (rate.toDouble() - mean) / count
        peak = maxOf(peak, rate)
    }
    if (count == 0) return null
    return TransferSpeedSummary(count, mean.toLong().coerceIn(0L, peak), peak)
}

/** Keeps measurements for one generation of a transfer during one panel visit. */
internal class TransferSpeedHistoryState(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    init {
        require(capacity > 0)
        require(windowMs > 0)
    }

    private val samples = ArrayDeque<TransferSpeedPoint>(capacity)
    private var transferId: String? = null
    private var generation: Long? = null

    fun observe(
        transferId: String,
        generation: Long,
        elapsedRealtimeMs: Long,
        measuredBytesPerSecond: Long?,
        paused: Boolean,
    ): Boolean {
        require(elapsedRealtimeMs >= 0)
        if (this.transferId != transferId || this.generation != generation) {
            clear()
            this.transferId = transferId
            this.generation = generation
        }
        val lastTime = samples.lastOrNull()?.elapsedRealtimeMs
        if (lastTime != null && elapsedRealtimeMs <= lastTime) return false

        // A pause is a gap, not a measured zero. A resumed transfer starts a new
        // segment with its first actual value; no paused duration is interpolated.
        val value = when {
            paused -> null
            measuredBytesPerSecond == null -> null
            measuredBytesPerSecond < 0L -> null
            else -> measuredBytesPerSecond
        }
        samples.addLast(TransferSpeedPoint(elapsedRealtimeMs, value))
        prune(elapsedRealtimeMs)
        while (samples.size > capacity) samples.removeFirst()
        return true
    }

    fun snapshot(transferId: String, generation: Long, nowElapsedRealtimeMs: Long? = null): List<TransferSpeedPoint> {
        if (this.transferId != transferId || this.generation != generation) return emptyList()
        nowElapsedRealtimeMs?.let(::prune)
        return samples.toList()
    }

    fun clear() {
        samples.clear()
        transferId = null
        generation = null
    }

    private fun prune(now: Long) {
        while (samples.isNotEmpty() && now - samples.first().elapsedRealtimeMs > windowMs) {
            samples.removeFirst()
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 60
        const val DEFAULT_WINDOW_MS = 5 * 60 * 1000L
    }
}
