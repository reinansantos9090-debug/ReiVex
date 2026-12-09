package com.reivex.browser.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat

internal object DownloadOutcomeChannels {
    private const val PREFS = "download_outcome_notifications"
    private const val SPLIT_FAILURE = "separate_failure_v1"
    private const val QUEUE_FINISHED_AT = "queue_finished_enabled_epoch_v1"
    private const val INTERCEPTION_REPEAT = "new_link_realert_v1"
    const val FAILURE_TAG = "reivex.download.failure"

    private fun preference(context: Context, key: String) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).readDownloadBoolean(key, false)

    private fun setPreference(context: Context, key: String, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, enabled).apply()
    }

    fun userOptedIn(context: Context) = preference(context, SPLIT_FAILURE)
    fun setOptIn(context: Context, enabled: Boolean) = setPreference(context, SPLIT_FAILURE, enabled)

    fun queueFinishedEnabledAt(context: Context): Long = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(QUEUE_FINISHED_AT, 0L)
    }.getOrDefault(0L).coerceAtLeast(0L)

    fun queueFinishedEnabled(context: Context) = queueFinishedEnabledAt(context) > 0L

    fun setQueueFinishedEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        if (enabled) edit.putLong(QUEUE_FINISHED_AT, System.currentTimeMillis())
        else edit.remove(QUEUE_FINISHED_AT)
        edit.apply()
    }

    fun alertEachIntercept(context: Context) = preference(context, INTERCEPTION_REPEAT)
    fun setAlertEachIntercept(context: Context, enabled: Boolean) = setPreference(context, INTERCEPTION_REPEAT, enabled)

    private fun legacyKey(event: DownloadAlertEvent, sound: Boolean) =
        "legacy_${event.channelId}_${if (sound) "sound" else "vibration"}"

    fun legacyAlert(context: Context, event: DownloadAlertEvent, sound: Boolean) =
        preference(context, legacyKey(event, sound))

    fun setLegacyAlert(context: Context, event: DownloadAlertEvent, sound: Boolean, enabled: Boolean) =
        setPreference(context, legacyKey(event, sound), enabled)

    /** Android 7 predates channels. Android still decides whether to interrupt the user. */
    fun applyLegacyAlerts(
        builder: NotificationCompat.Builder, context: Context, event: DownloadAlertEvent,
    ): NotificationCompat.Builder = builder.apply {
        if (Build.VERSION.SDK_INT < 26) {
            if (legacyAlert(context, event, sound = true)) setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            if (legacyAlert(context, event, sound = false)) setVibrate(longArrayOf(0, 180))
            DownloadAlertCustomization.applyLegacy(this, context, event)
        }
    }

    fun ensureOriginal(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(DownloadOutcomeNotificationPolicy.ACTIVE_CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(DownloadOutcomeNotificationPolicy.SUCCESS_CHANNEL_ID, "Downloads concluídos", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    fun ensureFailure(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID) != null) return
        manager.createNotificationChannel(NotificationChannel(
            DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID, "Falhas de download", NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Som e vibração opcionais, configurados no Android."
            setSound(null, null)
            enableVibration(false)
        })
    }

    fun ensureEvent(context: Context, event: DownloadAlertEvent) {
        if (Build.VERSION.SDK_INT < 26) return
        when (event) {
            DownloadAlertEvent.SUCCESS -> ensureOriginal(context)
            DownloadAlertEvent.FAILURE -> ensureFailure(context)
            DownloadAlertEvent.INTERCEPTION, DownloadAlertEvent.QUEUE -> {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                if (manager.getNotificationChannel(event.channelId) != null) return
                val name = if (event == DownloadAlertEvent.INTERCEPTION) "Links detectados" else "Fila de downloads finalizada"
                manager.createNotificationChannel(NotificationChannel(
                    event.channelId, name, NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    if (event == DownloadAlertEvent.QUEUE) {
                        description = "Avisa quando o último download termina e não há tarefas pendentes."
                        setSound(null, null)
                        enableVibration(false)
                    }
                })
            }
        }
    }

    fun legacyAllowsSplit(manager: NotificationManager): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val existing = manager.getNotificationChannel(DownloadOutcomeNotificationPolicy.ACTIVE_CHANNEL_ID) ?: return false
        if (existing.importance <= NotificationManager.IMPORTANCE_MIN) return false
        if (Build.VERSION.SDK_INT < 29) return existing.importance >= NotificationManager.IMPORTANCE_DEFAULT
        if (existing.hasUserSetImportance() && existing.importance <= NotificationManager.IMPORTANCE_LOW) return false
        if (Build.VERSION.SDK_INT >= 30 && existing.hasUserSetSound() && existing.sound == null) return false
        return true
    }

    fun settings(context: Context, id: String): Intent =
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, id)
}
