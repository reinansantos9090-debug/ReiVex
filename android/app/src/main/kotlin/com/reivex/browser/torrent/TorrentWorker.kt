package com.reivex.browser.torrent
import com.reivex.browser.diagnostics.DiagnosticEvent
import com.reivex.browser.diagnostics.ReiVexDiagnostics

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class TorrentWorker(context: Context, parameters: WorkerParameters): CoroutineWorker(context,parameters) {
    override suspend fun doWork(): Result {
        if (Build.VERSION.SDK_INT < 26) return Result.failure()
        val id=inputData.getString("id")?.takeIf { it.matches(Regex("[0-9a-f-]{36}")) } ?: return Result.failure()
        val seed = inputData.getBoolean("seed", false)
        ReiVexDiagnostics.note(DiagnosticEvent.TORRENT_WORKER_BEGIN, if (seed) 1 else 0)
        val manager=applicationContext.getSystemService(NotificationManager::class.java)
        val notificationId=(if (seed) 100_000 else 30_000)+(id.hashCode() and 0xFFFF)
        val channel="reivex_torrent"
        manager?.createNotificationChannel(NotificationChannel(channel,"Torrents",NotificationManager.IMPORTANCE_LOW))
        fun notification(job: TorrentJob?) = NotificationCompat.Builder(applicationContext,channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(job?.title ?: "Preparando torrent")
            .setContentText(if (seed) "Semeando torrent" else "Baixando torrent")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                val total=job?.total ?: 0L
                if (total>0L) setProgress(100,((job!!.downloaded.toDouble()/total)*100).toInt().coerceIn(0,100),false)
                else setProgress(0,0,true)
            }.build()
        if (Build.VERSION.SDK_INT < 34) setForeground(ForegroundInfo(notificationId,notification(null)))
        return try {
            val more = withContext(Dispatchers.IO) {
                val queue = TorrentQueue.get(applicationContext)
                val notify: (TorrentJob) -> Unit = { progress ->
                    runCatching { manager?.notify(notificationId, notification(progress)) }
                }
                if (seed) queue.seed(id, notify) else queue.transfer(id, notify)
            }
            if (more) Result.retry() else Result.success()
        } finally {
            ReiVexDiagnostics.note(DiagnosticEvent.TORRENT_WORKER_END)
            manager?.cancel(notificationId)
        }
    }
}
