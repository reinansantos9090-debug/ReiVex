package com.reivex.browser.dashboard

import com.reivex.browser.downloads.DownloadItem

/** Counts actual queue entries without stale speeds or cancelled transfers. */
internal data class DownloadHubTotals(
    val active: Int = 0, val queued: Int = 0, val needsReview: Int = 0,
    val completed: Int = 0, val bytesPerSecond: Long = 0,
    val finishing: Int = 0,
)

internal fun downloadHubTotals(items: List<DownloadItem>): DownloadHubTotals {
    var active = 0
    var queued = 0
    var needsReview = 0
    var completed = 0
    var rate = 0L
    var finishing = 0
    for (item in items) {
        when (item.state) {
            "DOWNLOADING" -> {
                active++
                val measured = item.json.optLong("speed").coerceAtLeast(0)
                rate += measured.coerceAtMost(Long.MAX_VALUE - rate)
            }
            "QUEUED", "WAITING" -> queued++
            "VERIFYING", "SAVING" -> { queued++; finishing++ }
            "PAUSED", "ERROR", "CORRUPT" -> needsReview++
            "COMPLETE" -> completed++
        }
    }
    return DownloadHubTotals(active, queued, needsReview, completed, rate, finishing)
}
