package com.reivex.browser.downloads

import android.content.Context
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class DownloadServiceCommand { START, STOP, RESTART }
internal enum class DownloadIdleDelay(val label: String, val milliseconds: Long) {
    NONE("Imediato (padrão)", 0L), SHORT("Após 5 segundos", 5_000L), LONG("Após 15 segundos", 15_000L);
    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.name == value } ?: NONE
    }
}

internal data class DownloadServiceAdmission(val enabled: Boolean = true, val revision: Long = 0L) {
    fun accepts(expectedRevision: Long?) = enabled && (expectedRevision == null || expectedRevision == revision)
    fun changed(enabled: Boolean) =
        if (this.enabled == enabled) this else DownloadServiceAdmission(enabled, if (revision == Long.MAX_VALUE) 1L else revision + 1L)
}

/** No additional Android Service. The controls are an admission gate over the existing UIDT/worker. */
internal object DownloadManualService {
    const val JOB_EPOCH = "reivex.downloads.service_revision"
    const val WAKE_TAG = "reivex.downloads.delayed_wake"
    private const val PREFS = "reivex.download_service"
    private val operation = Mutex()
    private val pendingRegistrations = Mutex()

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(context: Context): DownloadServiceAdmission {
        val raw = prefs(context).all
        return DownloadServiceAdmission(
            (raw["enabled"] as? Boolean) ?: true,
            (raw["revision"] as? Long)?.coerceAtLeast(0L) ?: 0L,
        )
    }

    fun admits(context: Context, revision: Long? = null) = read(context).accepts(revision)

    fun idleDelay(context: Context): DownloadIdleDelay =
        DownloadIdleDelay.fromStored(prefs(context).readDownloadString("idle_delay", null))

    fun setIdleDelay(context: Context, delay: DownloadIdleDelay) {
        prefs(context).edit().putString("idle_delay", delay.name).apply()
    }

    fun stopAsSoonAsDrained(context: Context): Boolean = prefs(context).readDownloadBoolean("drain_idle_now", false)

    fun setStopAsSoonAsDrained(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("drain_idle_now", enabled).apply()
    }

    /** A stop waits for a registration already inside the platform transaction, then cancels it. */
    suspend fun register(context: Context, revision: Long, action: suspend () -> Unit): Boolean =
        pendingRegistrations.withLock {
            if (!admits(context, revision)) return@withLock false
            action()
            true
        }

    private fun write(context: Context, enabled: Boolean) {
        val state = read(context).changed(enabled)
        check(prefs(context).edit().putBoolean("enabled", state.enabled).putLong("revision", state.revision).commit())
    }

    suspend fun control(context: Context, command: DownloadServiceCommand) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        operation.withLock {
            if (command != DownloadServiceCommand.START) {
                write(app, enabled = false)
                pendingRegistrations.withLock {
                    DownloadScheduling.stopManualRunner(app)
                    WorkManager.getInstance(app).cancelAllWorkByTag(WAKE_TAG).await()
                    DownloadQueueBoundaryAlarm.reconcile(app, null)
                }
                runCatching {
                    DownloadSnapshots.refresh(app)
                    DownloadScheduling.publish(app)
                }
            }
            if (command != DownloadServiceCommand.STOP) {
                write(app, enabled = true)
                DownloadScheduling.schedule(app, userInitiated = true, ensureSuccessor = true)
            }
        }
    }
}
