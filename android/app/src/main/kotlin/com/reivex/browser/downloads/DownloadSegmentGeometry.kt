package com.reivex.browser.downloads

internal const val DOWNLOAD_HTTP_PART_MIB = "downloads.http_part_mib"
internal const val DOWNLOAD_HTTP_MIN_PART_KIB = "downloads.http_min_part_kib"
internal val downloadHttpMinPartChoices = listOf("0", "512", "1024", "2048", "4096")

internal fun downloadHttpMinPartBytes(raw: String?): Long =
    raw?.takeIf { it in downloadHttpMinPartChoices }?.toLongOrNull()?.times(1024L) ?: 0L

internal fun downloadHttpPartWorkerCeiling(connections: Int, minimumPartBytes: Long, rateLimited: Boolean): Int {
    val maximum = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    val minimum = minimumPartBytes.coerceIn(0L, if (rateLimited) MIB else MAX_WAVE_BYTES)
    return if (minimum == 0L) maximum else minOf(maximum.toLong(), MAX_WAVE_BYTES / minimum).toInt()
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
): List<LongRange> {
    if (start < 0 || start >= total) return emptyList()
    val count = downloadHttpPartWorkerCeiling(connections, minimumPartBytes, rateLimited)
    val requested = if (rateLimited || partPreference !in downloadHttpPartChoices) 1 else partPreference.toInt()
    val minimum = minimumPartBytes.coerceIn(0L, if (rateLimited) MIB else MAX_WAVE_BYTES)
    val requestedBytes = maxOf(requested * MIB, minimum)
    val bytes = minOf(requestedBytes, MAX_WAVE_BYTES / count).coerceAtLeast(1L)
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
