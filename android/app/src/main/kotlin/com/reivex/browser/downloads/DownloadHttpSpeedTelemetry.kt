package com.reivex.browser.downloads

import android.os.SystemClock
import java.util.UUID

/** Shares the runner's measurements with the dialog in the same process. */
internal object DownloadHttpSpeedTelemetry {
    val history = DownloadHttpTransferHistory(SystemClock::elapsedRealtime)

    fun start(id: String, generation: Long): DownloadHttpTransferHistory.Attempt? =
        transferId(id)?.takeIf { generation >= 0 }?.let { history.start(it, generation) }

    fun transferId(id: String): UUID? =
        if (id.length != 36) null else try {
            UUID.fromString(id)
        } catch (_: IllegalArgumentException) {
            null
        }
}
