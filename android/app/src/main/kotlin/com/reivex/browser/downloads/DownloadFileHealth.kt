package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.os.OperationCanceledException
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

internal enum class DownloadFileHealth {
    MISSING_LOCAL,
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
                // A successful open is evidence of access. Pipe-backed providers may not expose a size.
                context.contentResolver.openFileDescriptor(output, "r", signal)?.use { descriptor ->
                    DownloadFileHealthPolicy.compare(recordedSize, descriptor.statSize)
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
