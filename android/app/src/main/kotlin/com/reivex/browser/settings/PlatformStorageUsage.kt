package com.reivex.browser.settings

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException
import android.system.Os
import android.system.OsConstants

internal data class PlatformStorageUsage(
    val total: Long,
    val app: Long,
    val dataWithoutCache: Long,
    val cache: Long,
) {
    companion object {
        fun fromSystem(app: Long, data: Long, cache: Long): PlatformStorageUsage {
            val code = app.coerceAtLeast(0)
            val allData = data.coerceAtLeast(0)
            val temporary = cache.coerceAtLeast(0)
            // Android's data figure already includes cache.
            val total = code + allData.coerceAtMost(Long.MAX_VALUE - code)
            return PlatformStorageUsage(total, code, (allData - temporary).coerceAtLeast(0), temporary)
        }
    }
}

/** Call on an IO dispatcher. No storage-wide permission or shared-folder scan. */
internal fun readOwnStorageUsage(context: Context): PlatformStorageUsage? {
    if (Build.VERSION.SDK_INT < 26) return null
    return try {
        val manager = context.getSystemService(StorageStatsManager::class.java) ?: return null
        val info = context.applicationInfo
        val stats = manager.queryStatsForPackage(info.storageUuid, context.packageName, Process.myUserHandle())
        PlatformStorageUsage.fromSystem(stats.appBytes, stats.dataBytes, stats.cacheBytes)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }
}

/** Counts only the app's own mounted directories; never traverses SAF or shared user folders. */
internal fun measureExternalAppFiles(
    folders: List<File>,
    maxEntries: Int = 20_000,
    isSymbolicLink: (File) -> Boolean = { OsConstants.S_ISLNK(Os.lstat(it.path).st_mode) },
): Long? {
    if (folders.isEmpty() || maxEntries <= 0) return null
    return runCatching {
        var remaining = maxEntries
        var total = 0L
        val pending = ArrayDeque(folders.distinct())
        while (pending.isNotEmpty()) {
            if (--remaining < 0) return null
            val file = pending.removeLast()
            if (isSymbolicLink(file)) continue
            if (file.isDirectory) {
                val children = file.listFiles() ?: return null
                if (children.size > remaining - pending.size) return null
                pending.addAll(children)
            } else if (file.isFile) {
                total += file.length().coerceIn(0L, Long.MAX_VALUE - total)
            } else return null
        }
        total
    }.getOrNull()
}
