package com.reivex.browser.downloads

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

internal object DownloadOutcomeChannels {
    private const val PREFS = "download_outcome_notifications"
    private const val SPLIT_FAILURE = "separate_failure_v1"
    const val FAILURE_TAG = "reivex.download.failure"

    fun userOptedIn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SPLIT_FAILURE, false)

    fun setOptIn(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(SPLIT_FAILURE, enabled).apply()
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

    fun splitBlock(context: Context): DownloadOutcomeNotificationPolicy.SplitBlock? {
        val manager = context.getSystemService(NotificationManager::class.java)
        return DownloadOutcomeNotificationPolicy.splitBlock(
            quiet = SmartDownloadClipboard(context).silencesStatus(),
            appAllows = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
            oldChannelAllows = legacyAllowsSplit(manager),
        )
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
