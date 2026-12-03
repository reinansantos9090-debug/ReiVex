package com.reivex.browser.settings

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.IOException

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
