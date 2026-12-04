package com.reivex.browser.downloads

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun isDownloadSubtitle(name: String): Boolean =
    name.substringBefore('?').substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in setOf("srt", "vtt", "ass", "ssa", "ttml")

internal fun advancedDownloadPublicDirectory(name: String, prefs: DownloadAdvancedPreferences): String =
    when {
        isDownloadSubtitle(name) && prefs.enabled(AdvancedDownloadFlag.SUBTITLE_VIDEO_FOLDER) -> "Download/ReiVex/Vídeos/"
        prefs.enabled(AdvancedDownloadFlag.CATEGORY_FOLDERS) -> "Download/ReiVex/${DownloadCategory.from("", name).label}/"
        else -> "Download/ReiVex/"
    }

internal object DownloadAdvancedCleanup {
    private fun directory(context: Context) = File(context.cacheDir, "deferred-media-cleanup")
    private val guard = Any()
    fun defer(context: Context, file: File) {
        synchronized(guard) {
            val target = File(directory(context).apply { mkdirs() }, UUID.randomUUID().toString())
            // If the source volume differs from cache, cleaning now is less expensive than copying.
            if (!file.renameTo(target)) { file.delete(); return }
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork("reivex.media.cleanup", ExistingWorkPolicy.APPEND_OR_REPLACE,
                    OneTimeWorkRequestBuilder<DownloadAdvancedCleanupWorker>().build())
            }.onFailure { target.delete() }
        }
    }
    fun clear(context: Context): Int = synchronized(guard) {
        directory(context).listFiles().orEmpty().count { it.isFile && it.delete() }
    }
}

class DownloadAdvancedCleanupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        DownloadAdvancedCleanup.clear(applicationContext)
        Result.success()
    }
}
