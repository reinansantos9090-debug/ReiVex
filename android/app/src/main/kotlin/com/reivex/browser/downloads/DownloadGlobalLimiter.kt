package com.reivex.browser.downloads

import kotlinx.coroutines.delay

internal const val DOWNLOAD_GLOBAL_RATE = "downloads.global_rate_kib"
internal const val DOWNLOAD_RETRY_LIMIT = "downloads.retry_limit"

internal fun readDownloadLimit(value: String?): Long =
    (value?.toLongOrNull() ?: 0L).takeIf { it in 256..4096 }?.times(1024) ?: 0L

internal fun readDownloadRetryLimit(value: String?): Int =
    (value?.toIntOrNull() ?: 0).takeIf { it in 1..10 } ?: 0

/** Paces body chunks across every owned connection in the single transfer runner. */
internal class DownloadGlobalLimiter(private val elapsedMillis: () -> Long) {
    @Volatile private var limit = 0L
    private var nextMillis = 0L
    private var epoch = 0L

    @Synchronized fun setLimit(bytesPerSecond: Long) {
        if (limit == bytesPerSecond) return
        limit = bytesPerSecond
        nextMillis = 0L
        epoch++
    }

    fun readSize(remaining: Int): Int = if (limit > 0L) minOf(64 * 1024, remaining) else remaining

    internal data class Slot(val epoch: Long, val finishMillis: Long)
    @Synchronized internal fun reserve(bytes: Int): Slot? {
        val rate = limit
        if (rate <= 0L || bytes <= 0) return null
        val duration = (bytes.toLong() * 1000 + rate - 1) / rate
        nextMillis = maxOf(nextMillis, elapsedMillis()) + duration
        return Slot(epoch, nextMillis)
    }
    @Synchronized private fun remaining(slot: Slot): Long =
        if (epoch == slot.epoch) slot.finishMillis - elapsedMillis() else 0L

    suspend fun consume(bytes: Int) {
        if (limit <= 0L) return
        val slot = reserve(bytes) ?: return
        var wait = remaining(slot)
        // A preference change can release older reservations promptly.
        while (wait > 0L) {
            delay(minOf(wait, 100L))
            wait = remaining(slot)
        }
    }
}

internal fun downloadEligible(earliestStart: Long, nextRetry: Long, now: Long): Boolean =
    now >= maxOf(earliestStart, nextRetry)
