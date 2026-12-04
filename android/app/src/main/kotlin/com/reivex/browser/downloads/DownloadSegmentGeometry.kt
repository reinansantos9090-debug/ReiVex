package com.reivex.browser.downloads

internal const val DOWNLOAD_HTTP_PART_MIB = "downloads.http_part_mib"
internal val downloadHttpPartChoices = listOf("1", "2", "4")
private const val MIB = 1024L * 1024
private const val MAX_WAVE_MIB = 16
private const val MAX_WAVE_BYTES = MAX_WAVE_MIB * MIB

/** Plans one ordered wave without exceeding the previous maximum payload budget. */
internal fun downloadSegmentWave(
    start: Long, total: Long, connections: Int, partPreference: String,
    rateLimited: Boolean = false,
): List<LongRange> {
    if (start < 0 || start >= total) return emptyList()
    val count = connections.coerceIn(1,DOWNLOAD_MAX_HTTP_CONNECTIONS)
    val requested = if (rateLimited || partPreference !in downloadHttpPartChoices) 1 else partPreference.toInt()
    val requestedBytes = requested * MIB
    val bytes = minOf(requestedBytes, MAX_WAVE_BYTES / count).coerceAtLeast(1L)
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
