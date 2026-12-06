package com.reivex.browser.downloads

internal const val DOWNLOAD_HTTP_PART_MIB = "downloads.http_part_mib"
internal val downloadHttpPartChoices = listOf("1", "2", "4")
private const val MIB = 1024L * 1024
private const val MAX_WAVE_MIB = 16
private const val MAX_WAVE_BYTES = MAX_WAVE_MIB * MIB
private const val MIN_BALANCED_TAIL_PART = 512L * 1024

private fun downloadSegmentBytes(count: Int, partPreference: String, rateLimited: Boolean): Long {
    val requested = if (rateLimited || partPreference !in downloadHttpPartChoices) 1 else partPreference.toInt()
    return minOf(requested * MIB, MAX_WAVE_BYTES / count).coerceAtLeast(1L)
}

private fun downloadSegmentEnd(start: Long, total: Long, bytes: Long): Long =
    start + minOf(bytes, total - start)

/** Rolling refills plan only the range they need, using the unbalanced wave geometry. */
internal fun downloadRollingSegmentRange(
    start: Long, total: Long, connections: Int, partPreference: String, rateLimited: Boolean = false,
): LongRange? {
    if (start < 0 || start >= total) return null
    val count = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    val bytes = downloadSegmentBytes(count, partPreference, rateLimited)
    return start until downloadSegmentEnd(start, total, bytes)
}

/** Plans one ordered wave without exceeding the previous maximum payload budget. */
internal fun downloadSegmentWave(
    start: Long, total: Long, connections: Int, partPreference: String,
    rateLimited: Boolean = false,
    balanceTail: Boolean = false,
): List<LongRange> {
    if (start < 0 || start >= total) return emptyList()
    val count = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    val bytes = downloadSegmentBytes(count, partPreference, rateLimited)
    val remaining = total - start
    val baselineWindow = count * bytes
    if (balanceTail && !rateLimited && remaining < baselineWindow) {
        val baselineSlots = (remaining + bytes - 1) / bytes
        val slots = minOf(count.toLong(), remaining / MIN_BALANCED_TAIL_PART).toInt()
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
            val endExclusive = downloadSegmentEnd(position, total, bytes)
            add(position until endExclusive)
            position = endExclusive
        }
    }
}
