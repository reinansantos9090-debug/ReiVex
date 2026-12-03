package com.reivex.browser.updates

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

internal fun officialReleaseUri(source: ReleaseSource, release: ProjectRelease): Uri {
    require(ReleaseSource.validRepo(source.repository))
    val (owner, repository) = source.repository.split('/')
    return Uri.Builder().scheme("https").authority("github.com").appendPath(owner).appendPath(repository)
        .appendPath("releases").appendPath("tag").appendPath(release.tag).build()
}

internal object ReleaseNotifications {
    private const val CHANNEL = "reivex_project_releases"
    private fun preferences(context: Context) =
        context.getSharedPreferences("reivex_release_alerts", Context.MODE_PRIVATE)

    fun isEnabled(context: Context) = preferences(context).getBoolean("enabled", false)
    fun setEnabled(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean("enabled", value).apply()
    }

    fun show(context: Context, source: ReleaseSource, release: ProjectRelease) {
        if (!isEnabled(context)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Atualizações de projetos", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val intent = Intent(Intent.ACTION_VIEW, officialReleaseUri(source, release))
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Atualização de ${source.project}")
            .setContentText(release.tag)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        // Permission can be revoked between the checks and the post.
        try { manager.notify("release:${source.id}:${release.id}", 1, notification) } catch (_: SecurityException) { }
    }
}
