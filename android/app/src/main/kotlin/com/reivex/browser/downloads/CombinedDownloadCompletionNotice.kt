package com.reivex.browser.downloads

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.reivex.browser.torrent.TorrentActivity
import com.reivex.browser.torrent.TorrentQueue

/**
 * Only queue-backed HTTP (including adaptive media carried by that runner) and verified P2P
 * downloads emit this summary. Standalone copy/export tools and seeding do not.
 */
internal object CombinedDownloadCompletionNotice {
    enum class Engine { HTTP, TORRENT }

    private const val NOTICE_ID = 8704
    private val completion = CombinedDownloadCompletionPolicy()

    fun noteDownloadStarted() = completion.started()

    fun postingAllowed(context: Context, manager: NotificationManager, quiet: Boolean, optedInAt: Long): Boolean {
        if (optedInAt <= 0L || quiet) return false
        val permission = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val appEnabled = manager.areNotificationsEnabled()
        if (!permission || !appEnabled) return false
        DownloadOutcomeChannels.ensureEvent(context, DownloadAlertEvent.QUEUE)
        val channelEnabled = DownloadAlertCustomization.resolveChannel(context, DownloadAlertEvent.QUEUE) != null
        return DownloadOutcomeNotificationPolicy.queueFinishedAllowed(true, quiet, permission, appEnabled, channelEnabled)
    }

    /** Call only for a newly committed, current-process success, and outside queue write locks. */
    fun publishIfIdle(
        context: Context,
        source: Engine,
        completionAtMillis: Long,
        httpStore: DownloadStore? = null,
        sourceNoticeQuiet: Boolean = false,
    ) {
        val app = context.applicationContext
        val optIn = DownloadOutcomeChannels.queueFinishedEnabledAt(app)
        val wantsNotice = !sourceNoticeQuiet && optIn > 0L && completionAtMillis > optIn
        val wantsAction = runCatching { DownloadQueueDrainActions.isEnabled(app) }.getOrDefault(false)
        if (!wantsNotice && !wantsAction) return
        // Consume before calling Android. A crash/denial may lose an event, never replay it.
        if (!completion.consumeIfIdle {
            !(httpStore ?: DownloadStore(app)).hasOutstandingForCombinedQueueNotice() &&
                !TorrentQueue.hasOutstandingForCombinedQueueNotice(app)
        }) return
        // Queue automation and optional sound/reporting are independent opt-ins.
        if (wantsAction) runCatching { DownloadQueueDrainActions.onCombinedQueueFinished(app, completionAtMillis) }
        if (!wantsNotice || DownloadOutcomeChannels.queueFinishedEnabledAt(app) != optIn) return
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (!postingAllowed(app, manager, SmartDownloadClipboard(app).silencesStatus(), optIn)) return
        val target = when (source) {
            Engine.HTTP -> DownloadsActivity::class.java
            Engine.TORRENT -> TorrentActivity::class.java
        }
        val open = PendingIntent.getActivity(app, 0, Intent(app, target),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val channel = DownloadAlertCustomization.resolveChannel(app, DownloadAlertEvent.QUEUE) ?: return
        val builder = NotificationCompat.Builder(app, channel)
            .setSmallIcon(DownloadScheduling.downloadStateIcon("COMPLETE"))
            .setContentTitle("Fila de downloads finalizada")
            .setContentText("Não há downloads pendentes nas filas HTTP e de torrents. Toque para ver os resultados.")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open).setAutoCancel(true)
        DownloadOutcomeChannels.applyLegacyAlerts(builder, app, DownloadAlertEvent.QUEUE)
        manager.notify(NOTICE_ID, builder.build())
    }
}
