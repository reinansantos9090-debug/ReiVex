package com.reivex.browser.downloads

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.reivex.browser.medialibrary.archive.AutomaticZipCleanupIncomplete
import com.reivex.browser.medialibrary.archive.AutomaticZipRejected
import com.reivex.browser.medialibrary.archive.SafeZipOperations
import com.reivex.browser.medialibrary.archive.SafeZipPathPolicy
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

internal object DownloadAutomaticZip {
    private const val WORK = "reivex.download.auto-zip"
    internal const val ID = "id"
    internal const val COMPLETED_AT = "completedAt"
    internal const val APPROVAL = "approval"
    internal const val CLAIM = "automaticZipAttemptedAt"

    /** Exactly .zip, not other containers (APKs/EPUBs etc.) which also use ZIP internals. */
    fun zipName(name: String) = name.length > 4 && name.endsWith(".zip", ignoreCase = true)

    fun schedule(
        context: Context,
        store: DownloadStore,
        prefs: DownloadAdvancedPreferences,
        id: String,
        name: String,
    ) {
        if (!zipName(name)) return
        val scheduleFailure = "O Android não conseguiu agendar a descompactação. O ZIP foi mantido."
        runCatching {
            val approval = prefs.automaticZipApproval() ?: return
            val item = store.get(id) ?: return
            val completedAt = item.completedAtEpochMillis ?: return
            if (item.json.optLong(CLAIM) == completedAt) return
            if (prefs.automaticZipTree.isBlank()) {
                prefs.recordAutomaticZipResult("Escolha uma pasta de extração e confira o ZIP concluído manualmente.")
                return
            }
            val request = OneTimeWorkRequestBuilder<DownloadAutomaticZipWorker>()
                .setInputData(workDataOf(ID to id, COMPLETED_AT to completedAt, APPROVAL to approval))
                .build()
            // One operation writes to the user-selected tree at a time. Worker domain
            // failures are handled as outcomes so subsequent ZIPs can still run.
            val result = WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request).result
            result.addListener({
                runCatching { result.get() }.onFailure {
                    runCatching { prefs.recordAutomaticZipResult(scheduleFailure) }
                }
            }, Executor { it.run() })
        }.onFailure { runCatching { prefs.recordAutomaticZipResult(scheduleFailure) } }
    }
}

class DownloadAutomaticZipWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(DownloadAutomaticZip.ID) ?: return@withContext Result.success()
        val approval = inputData.getString(DownloadAutomaticZip.APPROVAL) ?: return@withContext Result.success()
        val completedAt = inputData.getLong(DownloadAutomaticZip.COMPLETED_AT, 0)
        val ctx = applicationContext
        val prefs = DownloadAdvancedPreferences(ctx)
        val store = DownloadStore(ctx)

        fun report(message: String): Result {
            runCatching { prefs.recordAutomaticZipResult(message) }
            return Result.success() // Do not block the rest of the extraction chain.
        }

        fun checkApproved() {
            if (prefs.automaticZipApproval() != approval) throw AutomaticZipApprovalChanged()
        }

        if (prefs.automaticZipApproval() != approval) return@withContext Result.success()
        try {
            val item = store.get(id)?.takeIf { it.completedAtEpochMillis == completedAt }
                ?: return@withContext Result.success()
            if (!DownloadAutomaticZip.zipName(item.name)) return@withContext Result.success()

            // Claim in the same store transaction that verifies the currently published
            // item. A stopped/restarted worker never writes another copy of this ZIP's
            // output, including if the first run had already finished before process death.
            var claimed = false
            store.mutate(id) { row ->
                val current = DownloadItem(row)
                if (current.completedAtEpochMillis == completedAt && current.output == item.output &&
                    current.bytes == item.bytes && current.total == item.total &&
                    row.optLong(DownloadAutomaticZip.CLAIM) != completedAt) {
                    row.put(DownloadAutomaticZip.CLAIM, completedAt)
                    claimed = true
                }
            }
            if (!claimed) {
                if (runAttemptCount > 0) {
                    return@withContext report("Uma extração foi interrompida. Confira a pasta antes de extrair o ZIP manualmente.")
                }
                return@withContext Result.success()
            }
            checkApproved()
            val tree = selectedDownloadTree(ctx, prefs.automaticZipTree)
                ?: return@withContext report("Autorize novamente a pasta de extração. O ZIP concluído foi mantido.")
            val recordedSize = DownloadFileHealthPolicy.recordedSize(item.bytes, item.total, item.completedAtEpochMillis)
            if (recordedSize == null || recordedSize > SafeZipPathPolicy.MAX_AUTOMATIC_SOURCE_BYTES) {
                return@withContext report("Tamanho do ZIP indisponível ou acima do limite automático. O original foi mantido.")
            }
            val archive = completedLibraryUri(ctx, item)
                ?: return@withContext report("O ZIP concluído não está mais acessível. Verifique o arquivo.")
            val folderName = "ReiVex ZIP ${DownloadStore.digest(id.toByteArray(Charsets.UTF_8)).take(20)}"
            val files = withTimeout(5 * 60_000L) {
                SafeZipOperations.extractAutomatically(ctx, archive, tree, recordedSize, folderName, ::checkApproved)
            }
            report("Arquivos extraídos: $files. Pasta: $folderName. O ZIP foi mantido.")
        } catch (failure: Exception) {
            val cleanupFailed = failure.suppressed.any { it is AutomaticZipCleanupIncomplete }
            val suffix = if (cleanupFailed) " Verifique se ficou uma pasta incompleta." else ""
            when (failure) {
                is AutomaticZipApprovalChanged -> report("Extração cancelada após a alteração da configuração. O ZIP foi mantido.$suffix")
                is TimeoutCancellationException -> report("Tempo limite de extração atingido. O ZIP foi mantido.$suffix")
                is CancellationException -> {
                    report("Extração interrompida. O ZIP foi mantido.$suffix")
                    throw failure
                }
                is AutomaticZipRejected -> report("ZIP protegido, incompatível ou acima dos limites de segurança. O original foi mantido.")
                is SecurityException -> report("A pasta ou o ZIP não está acessível. Confira a autorização e tente manualmente.$suffix")
                else -> report("Não foi possível extrair o ZIP automaticamente. Confira o formato, os limites ou a pasta e tente manualmente.$suffix")
            }
        }
    }
}

private class AutomaticZipApprovalChanged : IllegalStateException()
