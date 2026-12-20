package com.reivex.browser.downloads

internal const val DOWNLOAD_HTTP_PART_MIB = "downloads.http_part_mib"
internal const val DOWNLOAD_HTTP_MIN_PART_KIB = "downloads.http_min_part_kib"
internal val downloadHttpMinPartChoices = listOf("0", "512", "1024", "2048", "4096")

internal fun downloadHttpMinPartBytes(raw: String?): Long =
    raw?.takeIf { it in downloadHttpMinPartChoices }?.toLongOrNull()?.times(1024L) ?: 0L

internal fun downloadHttpPartWorkerCeiling(
    connections: Int, minimumPartBytes: Long, rateLimited: Boolean,
    maxWaveBytes: Long = MAX_WAVE_BYTES,
): Int {
    val maximum = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    val budget = maxWaveBytes.coerceIn(1L, MAX_WAVE_BYTES)
    val minimum = minimumPartBytes.coerceIn(0L, if (rateLimited) MIB else budget)
    // At least one worker always runs, even if the memory budget is smaller
    // than the preferred minimum part; the budget then caps the part size.
    return if (minimum == 0L) maximum
        else minOf(maximum.toLong(), budget / minimum).toInt().coerceAtLeast(1)
}

/**
 * Process-wide budget for in-memory transfer payload (whole range parts held
 * until the ordered commit). Each file used to allow a 16 MiB wave, so five
 * parallel files could hold ~80 MiB of payload alone. The global cap is
 * min(32 MiB, heap/8) (floored at 8 MiB), split between the transfers active
 * right now; waves are replanned per wave, so a file that starts later
 * shrinks the next waves of the others instead of only its own. The
 * per-transfer floor of 4 MiB keeps progress possible on small heaps, at the
 * cost of exceeding the global cap when many files run on a tiny heap.
 */
internal object DownloadTransferMemoryBudget {
    private val activeTransfers = java.util.concurrent.atomic.AtomicInteger(0)

    /** Registers one multi-connection transfer until the returned handle closes. */
    fun enter(): AutoCloseable {
        activeTransfers.incrementAndGet()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) activeTransfers.decrementAndGet()
        }
    }

    fun perTransferBytes(): Long {
        val global = minOf(32L * MIB, maxOf(8L * MIB, Runtime.getRuntime().maxMemory() / 8))
        val active = activeTransfers.get().coerceAtLeast(1)
        return (global / active).coerceIn(4L * MIB, MAX_WAVE_BYTES)
    }
}

internal val downloadHttpPartChoices = listOf("1", "2", "4")
private const val MIB = 1024L * 1024
private const val MAX_WAVE_MIB = 16
private const val MAX_WAVE_BYTES = MAX_WAVE_MIB * MIB
private const val MIN_BALANCED_TAIL_PART = 512L * 1024

/** Plans one ordered wave without exceeding the previous maximum payload budget. */
internal fun downloadSegmentWave(
    start: Long, total: Long, connections: Int, partPreference: String,
    rateLimited: Boolean = false,
    balanceTail: Boolean = false,
    minimumPartBytes: Long = 0,
    maxWaveBytes: Long = MAX_WAVE_BYTES,
): List<LongRange> {
    if (start < 0 || start >= total) return emptyList()
    val budget = maxWaveBytes.coerceIn(1L, MAX_WAVE_BYTES)
    val count = downloadHttpPartWorkerCeiling(connections, minimumPartBytes, rateLimited, budget)
    val requested = if (rateLimited || partPreference !in downloadHttpPartChoices) 1 else partPreference.toInt()
    val minimum = minimumPartBytes.coerceIn(0L, if (rateLimited) MIB else budget)
    val requestedBytes = maxOf(requested * MIB, minimum)
    val bytes = minOf(requestedBytes, budget / count).coerceAtLeast(1L)
    val remaining = total - start
    val baselineWindow = count * bytes
    if (balanceTail && !rateLimited && remaining < baselineWindow) {
        val baselineSlots = (remaining + bytes - 1) / bytes
        val slots = minOf(count.toLong(), remaining / maxOf(MIN_BALANCED_TAIL_PART, minimum)).toInt()
        if (slots > baselineSlots) {
            val regular = remaining / slots
            val extra = remaining % slots
            var position = start
            return List(slots) { index ->
                val end = position + regular + if (index.toLong() < extra) 1L else 0L
                (position until end).also { position = end }
            }
        }
    }
    return buildList(count) {
        var position = start
        repeat(count) {
            if (position >= total) return@buildList
            val endExclusive = position + minOf(bytes,total-position)
            add(position until endExclusive)
            position = endExclusive
        }
    }
}
