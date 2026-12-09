package com.reivex.browser.downloads

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** A single inexact Android wake; existing WorkManager wakes remain the durable backup. */
internal object DownloadQueueBoundaryAlarm {
    const val ACTION = "com.reivex.browser.action.DOWNLOAD_QUEUE_BOUNDARY"
    private var registeredAt: Long? = null

    @Synchronized
    fun reconcile(context: Context, nextAt: Long?) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, DownloadQueueClockReceiver::class.java).setAction(ACTION)
        val immutable = PendingIntent.FLAG_IMMUTABLE
        if (nextAt == null) {
            PendingIntent.getBroadcast(context, 0, intent, immutable or PendingIntent.FLAG_NO_CREATE)?.let {
                manager.cancel(it)
                it.cancel()
            }
            registeredAt = null
            return
        }
        if (registeredAt == nextAt) return
        val alarm = PendingIntent.getBroadcast(context, 0, intent, immutable or PendingIntent.FLAG_UPDATE_CURRENT)
        // Not exact: Doze, app restrictions and the absence of permission may
        // delay execution. Every actual transfer still checks the window.
        manager.set(AlarmManager.RTC_WAKEUP, nextAt, alarm)
        registeredAt = nextAt
    }

    @Synchronized
    fun consumed() {
        registeredAt = null
    }
}

internal fun finishCompletedDownloadWindows(store: DownloadStore, groups: List<DownloadQueueGroup>, rows: List<DownloadItem>) {
    val auto = groups.filter { !it.held && it.window?.disableOnComplete == true }
    if (auto.isEmpty()) return
    val autoIds = auto.mapTo(hashSetOf()) { it.id }
    val byGroup = rows.filter { it.queueGroupId in autoIds }.groupBy { it.queueGroupId }
    for (group in auto) {
        val schedule = checkNotNull(group.window)
        val own = byGroup[group.id].orEmpty()
        if (own.any {
                it.state == "COMPLETE" && it.completedAtEpochMillis != null &&
                    it.json.optLong(QUEUED_SCHEDULE_CONFIGURED_AT) == schedule.configuredAt
            } && own.none { it.state !in setOf("COMPLETE", "CANCELLED") }
        ) store.finishDownloadQueueWindow(group.id, schedule)
    }
}
