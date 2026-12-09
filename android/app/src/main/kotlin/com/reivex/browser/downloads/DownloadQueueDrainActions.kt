package com.reivex.browser.downloads

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference

internal enum class DownloadDrainAction(val key: String) {
    CLOSE_INTERFACE("close_foreground_downloads"),
    CLEAR_PROGRESS("clear_stale_progress"),
}

/** Opt-in actions tied to the live verified queue-drain coordinator, not to an old history row. */
internal object DownloadQueueDrainActions {
    private const val PREFS = "reivex.download_drain_actions"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var foreground: WeakReference<DownloadsActivity>? = null
    private var resumedAt = 0L

    fun started(activity: DownloadsActivity) {
        foreground = WeakReference(activity)
        resumedAt = System.currentTimeMillis()
    }

    fun stopped(activity: DownloadsActivity) {
        if (foreground?.get() === activity) {
            foreground = null
            resumedAt = 0L
        }
    }

    private fun opts(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    internal fun enabledAt(context: Context, action: DownloadDrainAction): Long = runCatching {
        opts(context).getLong(action.key, 0L)
    }.getOrDefault(0L)
    fun isEnabled(app: Context): Boolean = DownloadDrainAction.entries.any { enabledAt(app, it) > 0L }
    fun setEnabled(context: Context, action: DownloadDrainAction, enabled: Boolean) {
        val edit = opts(context).edit()
        if (enabled) edit.putLong(action.key, System.currentTimeMillis()) else edit.remove(action.key)
        edit.apply()
    }

    fun onCombinedQueueFinished(app: Context, completionAtMillis: Long) {
        if (!isFresh(completionAtMillis, System.currentTimeMillis())) return
        if (shouldRun(enabledAt(app, DownloadDrainAction.CLEAR_PROGRESS), completionAtMillis)) runCatching {
            val manager = app.getSystemService(NotificationManager::class.java) ?: return@runCatching
            // Do not cancel the FGS/UIDT, sound/result channels, clipboard,
            // media notifications or any unrelated notification in ReiVex.
            manager.activeNotifications.forEach { current ->
                if (current.id >= 10_000 && current.tag == null &&
                    current.notification.group == "reivex.downloads" &&
                    current.notification.flags and Notification.FLAG_ONGOING_EVENT != 0 &&
                    DownloadSnapshots.items.value.none { item ->
                        item.state in DownloadState.pending &&
                            current.id == 10000 + (item.id.hashCode() and 0x3fffffff)
                    }) manager.cancel(current.id)
            }
        }
        if (shouldRun(enabledAt(app, DownloadDrainAction.CLOSE_INTERFACE), completionAtMillis)) {
            main.post {
                val activity = foreground?.get() ?: return@post
                if (resumedAt <= completionAtMillis && isFresh(completionAtMillis, System.currentTimeMillis()) &&
                    shouldRun(enabledAt(app, DownloadDrainAction.CLOSE_INTERFACE), completionAtMillis)) {
                    activity.finishDownloadsAfterDrain()
                }
            }
        }
    }

    internal fun shouldRun(enabledAt: Long, completedAt: Long) = enabledAt > 0L && completedAt > enabledAt
    internal fun isFresh(completedAt: Long, now: Long) = completedAt > 0L && completedAt <= now && now - completedAt <= 10_000L
}
