package com.reivex.browser.downloads

import android.os.SystemClock

internal enum class DownloadSpeedDisplay(val label: String) {
    CURRENT("Atual"), AVERAGE("Média desta tentativa");

    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.name == value } ?: CURRENT
    }
}

internal data class DownloadRateReading(val elapsedMs: Long, val averageBytesPerSecond: Long?)

/**
 * Process-local, monotonic transfer-attempt measurement. The baseline does not count bytes
 * recovered on disk. We never fill in a rate for a transfer we did not observe running.
 */
internal class DownloadAttemptMeasurements(private val elapsed: () -> Long) {
    class Token internal constructor(val id: String, val generation: Long)
    private data class Record(
        val token: Token,
        var startedAt: Long,
        var startingBytes: Long,
        var lastBytes: Long,
        var endedAt: Long? = null,
    )

    private val active = mutableMapOf<String, Record>()
    private val finished = linkedMapOf<String, Record>()

    @Synchronized fun begin(id: String, generation: Long, bytes: Long): Token =
        Token(id, generation).also { token ->
            finished.remove(id)
            active[id] = Record(token, elapsed(), bytes, bytes)
        }

    @Synchronized fun finish(token: Token) {
        val record = active[token.id]?.takeIf { it.token === token } ?: return
        active.remove(token.id)
        record.endedAt = elapsed()
        finished[token.id] = record
        while (finished.size > MAX_RECENT_FINISHED) finished.remove(finished.keys.first())
    }

    @Synchronized fun read(id: String, generation: Long, bytes: Long?, isRunning: Boolean): DownloadRateReading? {
        val record = (active[id] ?: finished[id])?.takeIf { it.token.generation == generation } ?: return null
        val now = record.endedAt ?: elapsed()
        // Resize/repair may reset the saved bytes. Do not attribute the previous attempt's bytes
        // to the new file or subtract from their natural counters.
        if (record.endedAt == null && isRunning && bytes != null && bytes >= 0L) {
            if (bytes < record.lastBytes) {
                record.startedAt = now
                record.startingBytes = bytes
            }
            record.lastBytes = bytes
        }
        val duration = (now - record.startedAt).coerceAtLeast(0L)
        val received = (record.lastBytes - record.startingBytes).coerceAtLeast(0L)
        val rate = if (duration >= 1000L && received > 0L)
            (received.toDouble() * 1000.0 / duration).toLong().takeIf { it > 0 }
        else null
        return DownloadRateReading(duration, rate)
    }

    private companion object {
        const val MAX_RECENT_FINISHED = 64
    }
}

internal val downloadAttemptMeasurements = DownloadAttemptMeasurements(SystemClock::elapsedRealtime)

internal fun DownloadItem.readDownloadMeasurement(): DownloadRateReading? =
    downloadAttemptMeasurements.read(id, generation, bytes.takeIf { state == "DOWNLOADING" }, state == "DOWNLOADING")

internal fun DownloadItem.downloadRate(display: DownloadSpeedDisplay): Long? =
    when (display) {
        DownloadSpeedDisplay.CURRENT ->
            json.optLong("speed").takeIf { state == "DOWNLOADING" && it > 0L }
        DownloadSpeedDisplay.AVERAGE ->
            if (state == "DOWNLOADING") readDownloadMeasurement()?.averageBytesPerSecond else null
    }
