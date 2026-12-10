package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

internal enum class DownloadFileHealth {
    MISSING_LOCAL,
    MOVED_OR_RENAMED,
    ACCESS_DENIED,
    SIZE_CHANGED,
    INDETERMINATE,
    NOT_CHECKED,
    SAME_SIZE,
    SIZE_UNAVAILABLE,
}

/** Keep the storage observation separate from what can be inferred about the original bytes. */
internal object DownloadFileHealthPolicy {
    fun recordedSize(bytes: Long, total: Long, completedAtEpochMillis: Long?): Long? =
        bytes.takeIf { completedAtEpochMillis != null && completedAtEpochMillis > 0 && it > 0 && it == total }

    fun compare(recordedSize: Long?, observedSize: Long?): DownloadFileHealth {
        if (recordedSize == null || recordedSize <= 0 || observedSize == null || observedSize < 0) {
            return DownloadFileHealth.SIZE_UNAVAILABLE
        }
        return if (recordedSize == observedSize) DownloadFileHealth.SAME_SIZE
        else DownloadFileHealth.SIZE_CHANGED
    }
}

/** Inspect only the registered output. Do not read file contents or log provider failures. */
internal fun inspectDownloadFile(
    context: Context,
    item: DownloadItem,
    signal: CancellationSignal,
): DownloadFileHealth {
    if (signal.isCanceled) return DownloadFileHealth.NOT_CHECKED
    if (item.state != "COMPLETE" || item.output.isBlank()) return DownloadFileHealth.INDETERMINATE
    val recordedSize = DownloadFileHealthPolicy.recordedSize(item.bytes, item.total, item.completedAtEpochMillis)
    val output = Uri.parse(item.output)
    return evaluateDownloadFileProbe {
        when (output.scheme) {
            "file" -> inspectLegacyFile(context, output, recordedSize)
            "content" -> {
                if (output.authority.isNullOrBlank()) return@evaluateDownloadFileProbe DownloadFileHealth.INDETERMINATE
                val storedFolder = item.json.optString(DOWNLOAD_COMPLETED_FOLDER_FINGERPRINT)
                    .takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                val media = ownedDownloadsLocator(context, output, signal)
                if (media is DownloadMediaLocator.Absent)
                    return@evaluateDownloadFileProbe completedMediaMissingHealth(storedFolder != null)
                // A successful open is evidence of access. Pipe-backed providers may not expose a size.
                context.contentResolver.openFileDescriptor(output, "r", signal)?.use { descriptor ->
                    val located = (media as? DownloadMediaLocator.Owned)?.let {
                        completedMediaLocationHealth(item.name, storedFolder, it.name, it.folderFingerprint)
                    }
                    located ?: DownloadFileHealthPolicy.compare(recordedSize, descriptor.statSize)
                } ?: DownloadFileHealth.INDETERMINATE
            }
            else -> DownloadFileHealth.INDETERMINATE
        }
    }
}

internal fun evaluateDownloadFileProbe(probe: () -> DownloadFileHealth): DownloadFileHealth = try {
    probe()
} catch (_: OperationCanceledException) {
    DownloadFileHealth.NOT_CHECKED
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: SecurityException) {
    DownloadFileHealth.ACCESS_DENIED
} catch (_: IOException) {
    // A provider's FileNotFoundException can also mean an offline provider or another
    // access failure. Only a checked app-owned legacy path can confirm absence.
    DownloadFileHealth.INDETERMINATE
} catch (_: RuntimeException) {
    // A failing provider may surface other unchecked framework exceptions.
    DownloadFileHealth.INDETERMINATE
}

private fun inspectLegacyFile(context: Context, output: Uri, recordedSize: Long?): DownloadFileHealth {
    if (!output.authority.isNullOrEmpty()) return DownloadFileHealth.INDETERMINATE
    val storage = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: return DownloadFileHealth.INDETERMINATE
    val state = Environment.getExternalStorageState(storage)
    if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) {
        return DownloadFileHealth.INDETERMINATE
    }
    // Same directory boundary as completedLegacyFile, including canonical symlink resolution.
    val allowed = File(storage, "ReiVex").canonicalFile
    val target = output.path?.let { File(it).canonicalFile } ?: return DownloadFileHealth.INDETERMINATE
    if (target.parentFile != allowed) return DownloadFileHealth.INDETERMINATE
    return try {
        val stat = Os.stat(target.path)
        when {
            !OsConstants.S_ISREG(stat.st_mode) -> DownloadFileHealth.INDETERMINATE
            !Os.access(target.path, OsConstants.R_OK) -> DownloadFileHealth.ACCESS_DENIED
            else -> DownloadFileHealthPolicy.compare(recordedSize, stat.st_size)
        }
    } catch (error: ErrnoException) {
        when (error.errno) {
            OsConstants.ENOENT -> DownloadFileHealth.MISSING_LOCAL
            OsConstants.EACCES, OsConstants.EPERM -> DownloadFileHealth.ACCESS_DENIED
            else -> DownloadFileHealth.INDETERMINATE
        }
    }
}

internal const val DOWNLOAD_COMPLETED_FOLDER_FINGERPRINT = "completedFolderFingerprint"

internal fun completedMediaLocationHealth(
    oldName: String, oldFolder: String?, currentName: String?, currentFolder: String?,
): DownloadFileHealth? {
    val renamed = !currentName.isNullOrBlank() && currentName != oldName
    val moved = oldFolder != null && currentFolder != null && oldFolder != currentFolder
    return if (renamed || moved) DownloadFileHealth.MOVED_OR_RENAMED else null
}

internal fun completedMediaMissingHealth(hadAppOwnedLocation: Boolean): DownloadFileHealth =
    if (hadAppOwnedLocation) DownloadFileHealth.MISSING_LOCAL else DownloadFileHealth.INDETERMINATE

private sealed interface DownloadMediaLocator {
    data object Absent : DownloadMediaLocator
    data class Owned(val name: String?, val folderFingerprint: String?) : DownloadMediaLocator
}

/**
 * Match a single registered MediaStore Downloads identifier. No folder traversal,
 * filename search, SAF provider guessing or scanning removable storage.
 */
private fun ownedDownloadsLocator(
    context: Context, output: Uri, signal: CancellationSignal?,
): DownloadMediaLocator? {
    if (Build.VERSION.SDK_INT < 29 || output.scheme != "content" || output.authority != MediaStore.AUTHORITY) return null
    val path = output.pathSegments
    if (path.size != 3 || path[0] !in setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY, MediaStore.VOLUME_EXTERNAL) ||
        path[1] != "downloads" ||
        (path[2].toLongOrNull() ?: 0L) <= 0L || output.query != null || output.fragment != null) return null
    // Missing rows on an unavailable volume say nothing about deletion or movement.
    if (Environment.getExternalStorageState() !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY) ||
        MediaStore.VOLUME_EXTERNAL_PRIMARY !in MediaStore.getExternalVolumeNames(context)) return null
    val projection = arrayOf(
        MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.VOLUME_NAME,
    )
    return context.contentResolver.query(output, projection, null, null, null, signal)?.use { rows ->
        if (!rows.moveToFirst()) return@use DownloadMediaLocator.Absent
        // EXTERNAL is Android's collection alias; the metadata must prove the physical primary volume.
        if (rows.count != 1 || rows.getString(0) != context.packageName ||
            rows.getString(3) != MediaStore.VOLUME_EXTERNAL_PRIMARY) return@use null
        val folder = rows.getString(2)?.takeIf(String::isNotBlank)
            ?.let { DownloadStore.digest(it.toByteArray(Charsets.UTF_8)) }
        DownloadMediaLocator.Owned(rows.getString(1), folder)
    }
}

internal fun captureOwnedCompletedFolderFingerprint(context: Context, output: Uri): String? =
    try { (ownedDownloadsLocator(context, output, null) as? DownloadMediaLocator.Owned)?.folderFingerprint }
    catch (_: RuntimeException) { null }
