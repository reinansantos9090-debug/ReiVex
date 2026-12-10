package com.reivex.browser.downloads

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.annotation.Keep
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Explicit opt-in. No app launch, alarm, new transfer service or direct foreground-service start. */
internal object DownloadBootAutomation {
    private const val KEY = "recover_after_boot"
    internal const val WORK = "reivex.download-boot-reconcile"

    fun isEnabled(context: Context): Boolean =
        DownloadAdvancedPreferences(context).store.readDownloadBoolean(KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        val component = ComponentName(context, DownloadBootReceiver::class.java)
        val pm = context.packageManager
        val previous = pm.getComponentEnabledSetting(component)
        pm.setComponentEnabledSetting(
            component,
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
        val saved = DownloadAdvancedPreferences(context).store.edit().putBoolean(KEY, enabled).commit()
        if (!saved) {
            pm.setComponentEnabledSetting(component, previous, PackageManager.DONT_KILL_APP)
            error("Não foi possível salvar a recuperação ao ligar.")
        }
    }
}

class DownloadBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !DownloadBootAutomation.isEnabled(context)) return
        val admission = DownloadManualService.read(context)
        if (!admission.enabled) return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    DownloadManualService.register(app, admission.revision) {
                        WorkManager.getInstance(app).enqueueUniqueWork(
                            DownloadBootAutomation.WORK,
                            ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequestBuilder<DownloadBootReconcileWorker>()
                                .addTag(DownloadManualService.WAKE_TAG)
                                .setInputData(androidx.work.workDataOf(DownloadManualService.JOB_EPOCH to admission.revision))
                                .build(),
                        ).await()
                    }
                }
            } catch (_: TimeoutCancellationException) {
                Log.w("ReiVexDownloads", "Android adiou a reconciliação da fila ao ligar.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Log.w("ReiVexDownloads", "Reconciliação da fila ao ligar indisponível.")
            } finally {
                pending.finish()
            }
        }
    }
}

@Keep
class DownloadBootReconcileWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val revision = inputData.getLong(DownloadManualService.JOB_EPOCH, -1L).takeIf { it >= 0 }
            if (!DownloadBootAutomation.isEnabled(applicationContext) ||
                !DownloadManualService.admits(applicationContext, revision)) return@withContext Result.success()
            val store = DownloadStore(applicationContext)
            store.ready()
            val held = store.heldDownloadQueueIds()
            if (store.all().any { it.state in DownloadState.pending && it.queueGroupId !in held } &&
                DownloadBootAutomation.isEnabled(applicationContext)) {
                // Same persisted constraints, delayed wakes and unique worker as
                // normal startup. UIDT requires an explicit foreground user action.
                DownloadScheduling.schedule(applicationContext, userInitiated = false, expectedServiceRevision = revision)
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}
