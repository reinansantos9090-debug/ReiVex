package com.reivex.browser.widgets

import java.math.BigInteger

/** All information permitted in the launcher's download widget, deliberately without source data. */
internal data class DownloadWidgetSnapshot(
    val active: Int,
    val waiting: Int,
    val bytePercent: Int?,
    val finishing: Boolean,
)

internal object DownloadWidgetPolicy {
    data class Transfer(val state: String, val bytes: Long?, val total: Long?, val adaptiveStream: Boolean = false)

    fun summarize(rows: Sequence<Transfer>): DownloadWidgetSnapshot {
        var active = 0
        var waiting = 0
        var finishing = false
        var allTotalsKnown = true
        var received = BigInteger.ZERO
        var expected = BigInteger.ZERO
        for (row in rows) {
            when (row.state) {
                "QUEUED", "WAITING" -> waiting++
                "VERIFYING", "SAVING" -> {
                    active++
                    finishing = true
                }
                "DOWNLOADING" -> {
                    active++
                    val bytes = row.bytes
                    val total = row.total
                    if (row.adaptiveStream || bytes == null || total == null || total <= 0L || bytes !in 0L..total) {
                        allTotalsKnown = false
                    } else if (allTotalsKnown) {
                        received += BigInteger.valueOf(bytes)
                        expected += BigInteger.valueOf(total)
                    }
                }
            }
        }
        val percent = if (active > 0 && !finishing && allTotalsKnown && expected.signum() > 0) {
            received.multiply(BigInteger.valueOf(100L)).divide(expected).toInt()
        } else null
        return DownloadWidgetSnapshot(active, waiting, percent, finishing)
    }

    /** Rate-limit changes in bytes alone; status and accuracy changes are never delayed. */
    fun shouldPublish(
        previous: DownloadWidgetSnapshot?,
        next: DownloadWidgetSnapshot?,
        lastPublishMs: Long,
        nowMs: Long,
    ): Boolean {
        if (next == previous) return false
        if (previous == null || next == null ||
            next.active != previous.active || next.waiting != previous.waiting ||
            next.finishing != previous.finishing ||
            (next.bytePercent == null) != (previous.bytePercent == null)
        ) return true
        return nowMs - lastPublishMs >= 4_000L
    }
}
