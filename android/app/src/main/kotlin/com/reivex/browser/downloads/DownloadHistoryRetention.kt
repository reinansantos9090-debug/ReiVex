package com.reivex.browser.downloads

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class DownloadHistoryPrunePage(val removedIds: List<String>, val nextRowId: Long)

internal object DownloadHistoryRetentionPolicy {
    val periods = listOf(0, 7, 30, 90, 180, 365)
    const val PAGE_SIZE = 128
    const val MAX_PAGES_PER_RUN = 4
    private const val DAY_MS = 86_400_000L

    fun cutoff(nowMillis: Long, days: Int): Long? =
        if (days <= 0 || days !in periods || nowMillis <= days * DAY_MS) null
        else nowMillis - days * DAY_MS

    fun isEligible(row: JSONObject, cutoff: Long): Boolean {
        if (row.opt("state") != "COMPLETE" || (row.opt("output") as? String).isNullOrBlank() ||
            row.has(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) ||
            row.has(CompletedDownloadRecordUndoPolicy.TOKEN_KEY) ||
            row.has(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) ||
            row.has(CompletedDownloadRecordUndoPolicy.SCOPE_KEY) ||
            row.optBoolean("transferCleanupPending")) return false
        val completedAt = when (val raw = row.opt("completedAtEpochMillis")) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> return false
        }
        return completedAt > 0 && completedAt < cutoff
    }
}

/** The retention setting is intentionally not imported from backups or enabled on upgrade. */
internal class DownloadHistoryRetention(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("download_history_retention_v1", Context.MODE_PRIVATE)

    fun days(): Int = (prefs.all[DAYS] as? Int)?.takeIf { it in DownloadHistoryRetentionPolicy.periods } ?: 0

    /** Caller must be on IO; serialize setting changes with bounded database pages. */
    fun update(selectedDays: Int) = synchronized(lock) {
        require(selectedDays in DownloadHistoryRetentionPolicy.periods)
        if (selectedDays != days()) check(prefs.edit().putInt(DAYS, selectedDays).remove(CURSOR).commit())
        if (selectedDays == 0) WorkManager.getInstance(app).cancelUniqueWork(WORK).result.get()
        else reconcileLocked()
    }

    fun reconcile() = synchronized(lock) {
        if (days() != 0) reconcileLocked()
    }

    private fun reconcileLocked() {
        val request = PeriodicWorkRequestBuilder<DownloadHistoryRetentionWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(24, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
            .result.get()
    }

    fun scanOnePage(nowMillis: Long): DownloadHistoryPrunePage? = synchronized(lock) {
        val cutoff = DownloadHistoryRetentionPolicy.cutoff(nowMillis, days()) ?: return null
        val cursor = (prefs.all[CURSOR] as? Long)?.coerceAtLeast(0L) ?: 0L
        val page = DownloadStore(app).pruneCompletedHistoryPage(cutoff, cursor)
        prefs.edit().putLong(CURSOR, page.nextRowId).apply()
        page
    }

    companion object {
        private val lock = Any()
        private const val WORK = "com.reivex.browser.download-history-retention-v1"
        private const val DAYS = "days"
        private const val CURSOR = "rowid_cursor"
    }
}

class DownloadHistoryRetentionWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val retention = DownloadHistoryRetention(applicationContext)
            val now = System.currentTimeMillis()
            repeat(DownloadHistoryRetentionPolicy.MAX_PAGES_PER_RUN) {
                if (isStopped) return@withContext Result.success()
                val page = retention.scanOnePage(now) ?: return@withContext Result.success()
                if (page.removedIds.isNotEmpty()) {
                    val ids = page.removedIds.toHashSet()
                    DownloadSnapshots.items.update { items -> items.filterNot { it.id in ids } }
                }
                if (page.nextRowId == 0L) return@withContext Result.success()
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
