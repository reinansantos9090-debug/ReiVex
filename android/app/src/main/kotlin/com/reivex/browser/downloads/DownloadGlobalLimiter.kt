package com.reivex.browser.downloads

import kotlinx.coroutines.delay

internal const val DOWNLOAD_GLOBAL_RATE = "downloads.global_rate_kib"
internal const val DOWNLOAD_BACKGROUND_RATE = "downloads.background_rate_kib"
internal const val DOWNLOAD_BACKGROUND_RATE_ENABLED = "downloads.background_rate_enabled"
internal const val DOWNLOAD_ITEM_RATE = "itemRateKiB"
internal val downloadableItemRates = listOf(0, 256, 512, 1024, 2048, 4096)
internal val editableItemRateStates = setOf("QUEUED", "WAITING", "PAUSED", "ERROR")
internal const val DOWNLOAD_RETRY_LIMIT = "downloads.retry_limit"

internal fun readDownloadLimit(value: String?): Long =
    (value?.toLongOrNull() ?: 0L).takeIf { it in 256..4096 }?.times(1024) ?: 0L

internal fun readBackgroundDownloadLimit(value: String?): Long =
    (value?.toLongOrNull() ?: 0L).takeIf { it in setOf(256L, 512L, 1024L, 2048L, 4096L) }?.times(1024) ?: 0L

internal fun effectiveDownloadLimit(globalLimit: Long, backgroundLimit: Long, capEnabled: Boolean, foreground: Boolean): Long =
    if (capEnabled && !foreground && backgroundLimit > 0L) {
        if (globalLimit > 0L) minOf(globalLimit, backgroundLimit) else backgroundLimit
    } else globalLimit

internal fun readDownloadRetryLimit(value: String?): Int =
    (value?.toIntOrNull() ?: 0).takeIf { it in 1..10 } ?: 0

internal interface DownloadChunkPacer {
    val rateLimited: Boolean get() = false
    fun readSize(remaining: Int): Int
    suspend fun consume(bytes: Int)
}

/** Paces body chunks across every owned connection in the single transfer runner. */
internal class DownloadGlobalLimiter(private val elapsedMillis: () -> Long) : DownloadChunkPacer {
    @Volatile private var limit = 0L
    private var nextMillis = 0L
    private var epoch = 0L

    @Synchronized fun setLimit(bytesPerSecond: Long) {
        if (limit == bytesPerSecond) return
        limit = bytesPerSecond
        nextMillis = 0L
        epoch++
    }

    override val rateLimited: Boolean get() = limit > 0L
    override fun readSize(remaining: Int): Int = if (rateLimited) minOf(64 * 1024, remaining) else remaining

    internal data class Slot(val epoch: Long, val finishMillis: Long)
    @Synchronized internal fun reserve(bytes: Int): Slot? {
        val rate = limit
        if (rate <= 0L || bytes <= 0) return null
        val duration = (bytes.toLong() * 1000 + rate - 1) / rate
        nextMillis = maxOf(nextMillis, elapsedMillis()) + duration
        return Slot(epoch, nextMillis)
    }
    @Synchronized internal fun remaining(slot: Slot): Long =
        if (epoch == slot.epoch) slot.finishMillis - elapsedMillis() else 0L

    override suspend fun consume(bytes: Int) {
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

/** One item timeline for all of its connections, in addition to the runner's global timeline. */
internal class DownloadCombinedPacer(
    private val global: DownloadGlobalLimiter,
    private val item: DownloadGlobalLimiter,
    private val domains: List<DownloadGlobalLimiter> = emptyList(),
) : DownloadChunkPacer {
    override val rateLimited: Boolean get() = global.rateLimited || item.rateLimited || domains.any { it.rateLimited }
    override fun readSize(remaining: Int): Int = domains.fold(item.readSize(global.readSize(remaining))) { size, domain ->
        domain.readSize(size)
    }

    internal data class Reservation(
        val global: DownloadGlobalLimiter.Slot?,
        val item: DownloadGlobalLimiter.Slot?,
        val domains: List<DownloadGlobalLimiter.Slot?> = emptyList(),
    )

    internal fun reserve(bytes: Int): Reservation =
        Reservation(global.reserve(bytes), item.reserve(bytes), domains.map { it.reserve(bytes) })

    internal fun remaining(slot: Reservation): Long {
        val waits = slot.domains.mapIndexedNotNull { index, reservation ->
            reservation?.let { domains[index].remaining(it) }
        }
        return maxOf(slot.global?.let(global::remaining) ?: 0L, slot.item?.let(item::remaining) ?: 0L,
            waits.maxOrNull() ?: 0L)
    }

    override suspend fun consume(bytes: Int) {
        if (!rateLimited) return
        val slot = reserve(bytes)
        var wait = remaining(slot)
        while (wait > 0L) {
            delay(minOf(wait, 100L))
            wait = remaining(slot)
        }
    }
}

internal fun downloadPacer(global: DownloadGlobalLimiter, rateKiB: Int, elapsed: () -> Long): DownloadChunkPacer {
    if (rateKiB == 0 || rateKiB !in downloadableItemRates) return global
    val item = DownloadGlobalLimiter(elapsed).apply { setLimit(rateKiB * 1024L) }
    return DownloadCombinedPacer(global, item)
}

internal fun downloadEligible(earliestStart: Long, nextRetry: Long, now: Long): Boolean =
    now >= maxOf(earliestStart, nextRetry)
