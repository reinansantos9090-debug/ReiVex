package com.reivex.browser.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.reivex.browser.R
import com.reivex.browser.dashboard.ReiVexHomeActivity

/** Separate status and offer channels: no clipboard contents on the lock screen. */
internal object SmartDownloadNotifications {
    const val ACTION_CHECK_CLIPBOARD = "com.reivex.browser.action.CHECK_CLIPBOARD"
    private const val SHORTCUT_CHANNEL = "reivex_clipboard_shortcut"
    private const val OFFER_CHANNEL = DownloadOutcomeNotificationPolicy.INTERCEPT_CHANNEL_ID
    const val SHORTCUT_ID = 7314
    private const val OFFER_ID = 7315
    private const val OPEN_SHORTCUT = 7316
    private const val OPEN_OFFER = 7317
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT

    private fun channel(context: Context, id: String, name: String, priority: Int): Boolean {
        if (Build.VERSION.SDK_INT < 26) return true
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(NotificationChannel(id, name, priority).apply {
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
        return manager.getNotificationChannel(id)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun sync(context: Context) {
        val smart = SmartDownloadClipboard(context)
        val manager = NotificationManagerCompat.from(context)
        val enabled = smart.isEnabled() && smart.showsNotification() && manager.areNotificationsEnabled() &&
            channel(context, SHORTCUT_CHANNEL, "Atalho do download inteligente", NotificationManager.IMPORTANCE_LOW)
        if (!enabled) {
            context.stopService(Intent(context, SmartDownloadLegacyService::class.java))
            manager.cancel(SHORTCUT_ID)
            clearOffer(context)
            return
        }
        if (Build.VERSION.SDK_INT < 29) {
            // Call only from a visible activity, after the user opted in.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, SmartDownloadLegacyService::class.java)) }
        } else {
            runCatching { manager.notify(SHORTCUT_ID, shortcut(context, legacy = false)) }
        }
    }

    fun shortcut(context: Context, legacy: Boolean): Notification {
        channel(context, SHORTCUT_CHANNEL, "Atalho do download inteligente", NotificationManager.IMPORTANCE_LOW)
        val home = Intent(context, ReiVexHomeActivity::class.java)
            .setAction(ACTION_CHECK_CLIPBOARD)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val open = PendingIntent.getActivity(context, OPEN_SHORTCUT, home, FLAGS)
        return NotificationCompat.Builder(context, SHORTCUT_CHANNEL)
            .setSmallIcon(R.drawable.ic_reivex_download_active)
            .setContentTitle("Download inteligente")
            .setContentText(if (legacy) "Monitorando novos links copiados. Toque para abrir o ReiVex."
                else "Toque para abrir o ReiVex e verificar o link copiado.")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build()
    }

    fun offer(context: Context, url: String) {
        val smart = SmartDownloadClipboard(context)
        val manager = NotificationManagerCompat.from(context)
        if (!smart.showsNotification() || !manager.areNotificationsEnabled()) return
        val channelReady = runCatching {
            DownloadOutcomeChannels.ensureEvent(context, DownloadAlertEvent.INTERCEPTION)
            Build.VERSION.SDK_INT < 26 ||
                (manager.getNotificationChannel(OFFER_CHANNEL)?.importance ?: NotificationManager.IMPORTANCE_NONE) >
                    NotificationManager.IMPORTANCE_NONE
        }.getOrDefault(false)
        if (!channelReady || !smart.freshlyAnnounced(url)) return
        val editor = Intent(context, DownloadsActivity::class.java)
            .putExtra("downloadUrl", url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(context, OPEN_OFFER, editor, FLAGS)
        val builder = NotificationCompat.Builder(context, OFFER_CHANNEL)
            .setSmallIcon(R.drawable.ic_reivex_download_active)
            .setContentTitle("Link de download detectado")
            .setContentText("Abra o editor para revisar e confirmar.")
            .setContentIntent(open).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(!DownloadOutcomeChannels.alertEachIntercept(context))
        if (smart.silencesStatus()) builder.setSilent(true)
        else DownloadOutcomeChannels.applyLegacyAlerts(builder, context, DownloadAlertEvent.INTERCEPTION)
        runCatching { manager.notify(OFFER_ID, builder.build()) }
    }

    fun clearOffer(context: Context) {
        NotificationManagerCompat.from(context).cancel(OFFER_ID)
        PendingIntent.getActivity(
            context, OPEN_OFFER, Intent(context, DownloadsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )?.cancel()
    }
}

/** Android 7–9 only. No foreground service or clipboard work on Android 10+. */
class SmartDownloadLegacyService : Service() {
    private val smart by lazy { SmartDownloadClipboard(applicationContext) }
    private var listening = false
    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            stopSelf()
        } else {
            val url = smart.suggestion(hasFocus = false, legacyMonitor = true)
            if (url == null) SmartDownloadNotifications.clearOffer(this)
            else SmartDownloadNotifications.offer(this, url)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 29 || !smart.isEnabled() || !smart.showsNotification()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(SmartDownloadNotifications.SHORTCUT_ID, SmartDownloadNotifications.shortcut(this, legacy = true))
        if (!listening) {
            listening = true
            smart.addListener(listener)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (listening) smart.removeListener(listener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
