package com.reivex.browser.downloads

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** UI and public list maintenance only. No profile or session data is read by the worker. */
internal class BrowserMaintenancePreferences(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("reivex.browser_maintenance", Context.MODE_PRIVATE)

    fun landscapeFullscreen(): Boolean = prefs.all[LANDSCAPE] as? Boolean ?: true
    fun setLandscapeFullscreen(value: Boolean) = prefs.edit().putBoolean(LANDSCAPE, value).apply()
    fun favoriteFoldersFirst(): Boolean = prefs.all[FOLDERS_FIRST] as? Boolean ?: false
    fun setFavoriteFoldersFirst(value: Boolean) = prefs.edit().putBoolean(FOLDERS_FIRST, value).apply()
    fun updateInterval(): Int = BrowserFilterUpdatePolicy.interval(prefs.all[INTERVAL] as? String)

    suspend fun setUpdateInterval(days: Int) = withContext(Dispatchers.IO) {
        scheduleLock.withLock {
            require(days in BrowserFilterUpdatePolicy.intervals)
            check(prefs.edit().putString(INTERVAL, days.toString()).commit())
            reconcileLocked(days)
        }
    }

    suspend fun reconcileFilterUpdates() = withContext(Dispatchers.IO) {
        scheduleLock.withLock { reconcileLocked(updateInterval()) }
    }

    private fun reconcileLocked(days: Int) {
        if (scheduledDays == days) return
        val manager = WorkManager.getInstance(app)
        if (days == 0) {
            manager.cancelUniqueWork(FILTER_WORK).result.get()
        } else {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()
            val work = PeriodicWorkRequestBuilder<BrowserFilterUpdateWorker>(days.toLong(), TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            manager.enqueueUniquePeriodicWork(FILTER_WORK, ExistingPeriodicWorkPolicy.UPDATE, work).result.get()
        }
        scheduledDays = days
    }

    private companion object {
        val scheduleLock = Mutex()
        var scheduledDays: Int? = null
        const val LANDSCAPE = "landscape_browser_fullscreen"
        const val FOLDERS_FIRST = "favorite_folders_first"
        const val INTERVAL = "filter_update_days"
        const val FILTER_WORK = "reivex.browser-filter-update-v1"
    }
}

@androidx.annotation.Keep
class BrowserFilterUpdateWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val days = BrowserMaintenancePreferences(applicationContext).updateInterval()
        if (days == 0) return Result.success()
        return try {
            BrowserFilterLists.refresh(applicationContext, force = false, intervalDays = days)
            // A transient source failure is reported; the periodic work will check again
            // on the next configured date rather than retrying on a tight loop.
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.failure()
        } catch (_: LinkageError) {
            Result.failure()
        }
    }
}

internal object BrowserFilterUpdateScheduling {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    fun ensureStarted(context: Context) {
        if (!running.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch {
            try {
                BrowserMaintenancePreferences(app).reconcileFilterUpdates()
            } catch (cancelled: CancellationException) {
                running.set(false)
                throw cancelled
            } catch (_: Exception) {
                running.set(false)
                android.util.Log.w("ReiVexFilters", "Não foi possível agendar as listas de filtros.")
            }
        }
    }
}
