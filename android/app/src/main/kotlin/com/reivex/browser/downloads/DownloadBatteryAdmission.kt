package com.reivex.browser.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

internal const val DOWNLOAD_MIN_BATTERY_TO_START = "downloads.min_battery_to_start"
internal val downloadBatteryStartChoices = listOf(0, 20, 25, 30, 40, 50)

internal fun parseDownloadBatteryStartMinimum(raw: String?): Int =
    raw?.toIntOrNull()?.takeIf { it in downloadBatteryStartChoices } ?: 0

internal data class DownloadBatteryReading(val percent: Int?, val charging: Boolean) {
    fun holdsNewDownload(minimum: Int): Boolean =
        minimum > 0 && !charging && percent != null && percent < minimum

    companion object {
        fun from(level: Int, scale: Int, charging: Boolean): DownloadBatteryReading =
            DownloadBatteryReading(
                if (scale > 0 && level in 0..scale) (level * 100L / scale).toInt() else null,
                charging,
            )
    }
}

internal fun downloadBatterySystemReading(level: Int, scale: Int, status: Int, plugged: Int): DownloadBatteryReading {
    val externallyPowered = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL || plugged > 0
    if (externallyPowered) return DownloadBatteryReading.from(level, scale, charging = true)
    if (plugged == 0 || status == BatteryManager.BATTERY_STATUS_DISCHARGING)
        return DownloadBatteryReading.from(level, scale, charging = false)
    // Without explicit unplugged/discharging information, even a valid level
    // is insufficient. NOT_CHARGING can mean connected but not charging.
    return DownloadBatteryReading(null, charging = false)
}

internal fun DownloadItem.isSubjectToBatteryStartMinimum(): Boolean = !json.hasReviewedRemoteMarker()

internal fun List<DownloadItem>.filteredForBatteryStart(holdHttp: Boolean): List<DownloadItem> =
    if (holdHttp) filterNot(DownloadItem::isSubjectToBatteryStartMinimum) else this

/** The sticky seed must not replace a newer callback, including one with no usable level. */
internal class DownloadBatteryReadingCache {
    @Volatile var latest: DownloadBatteryReading? = null
        private set

    @Synchronized fun seed(reading: DownloadBatteryReading?) {
        if (latest == null) latest = reading
    }

    @Synchronized fun update(reading: DownloadBatteryReading) {
        latest = reading
    }
}

/** One system-only sticky registration per active queue run, and no periodic battery I/O. */
internal class DownloadBatteryAdmission(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val reading = DownloadBatteryReadingCache()
    private var attempted = false
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            read(intent)?.let(reading::update)
        }
    }

    fun observeIfEligible(hasBatteryCandidate: Boolean) {
        if (!hasBatteryCandidate || attempted) return
        attempted = true
        try {
            // Android 14+ exempts receivers registered solely for a protected system broadcast
            // from explicit export flags. ACTION_BATTERY_CHANGED can only come from the system.
            val sticky = app.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            registered = true
            reading.seed(read(sticky))
        } catch (_: RuntimeException) {
            // An unavailable platform reading must not strand downloads.
        }
    }

    fun holdsHttp(minimum: Int): Boolean = reading.latest?.holdsNewDownload(minimum) == true

    // If a row no longer matches the ungoverned protocol seen by the planner, leave
    // a governed claim for the next observed pass, not an unobserved transaction.
    fun canAdmitHttp(minimum: Int, observedForPlan: Boolean): Boolean =
        minimum <= 0 || (observedForPlan && !holdsHttp(minimum))

    override fun close() {
        if (registered) {
            registered = false
            runCatching { app.unregisterReceiver(receiver) }
        }
    }

    private fun read(intent: Intent?): DownloadBatteryReading? {
        if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return null
        return try {
            downloadBatterySystemReading(
                level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
                scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1),
                status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
                plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            )
        } catch (_: RuntimeException) {
            DownloadBatteryReading.from(-1, -1, charging = false)
        }
    }
}
