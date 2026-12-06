package com.reivex.browser.downloads

import android.content.Context
import java.io.IOException

internal const val DOWNLOAD_FTPS_SOURCE = "reviewedFtpsSource"

internal const val DOWNLOAD_HTTP_TARGET_DAY_MIB = "downloads.body_budget_day_mib"
internal const val DOWNLOAD_HTTP_TARGET_MONTH_MIB = "downloads.body_budget_month_mib"
internal const val MAX_HTTP_TARGET_MIB = 1_048_576L
private const val BYTES_PER_MIB = 1_048_576L

internal data class DownloadTrafficBudgetStatus(
    val usage: DownloadTrafficBudgetUsage? = null,
    val deferUntil: Long? = null,
    val unavailable: Boolean = false,
)

internal fun httpTargetBytes(raw: String?): Long =
    raw?.toLongOrNull()?.takeIf { it in 0..MAX_HTTP_TARGET_MIB }?.times(BYTES_PER_MIB) ?: 0L

internal fun downloadTrafficBudgetTargets(context: Context): DownloadTrafficBudgetTargets {
    val prefs = DownloadAdvancedPreferences(context).store
    fun value(key: String): Long = httpTargetBytes(runCatching { prefs.getString(key, "0") }.getOrNull())
    return DownloadTrafficBudgetTargets(value(DOWNLOAD_HTTP_TARGET_DAY_MIB), value(DOWNLOAD_HTTP_TARGET_MONTH_MIB))
}

internal fun downloadTrafficBudgetStatus(
    context: Context, now: Long,
    targets: DownloadTrafficBudgetTargets = downloadTrafficBudgetTargets(context),
): DownloadTrafficBudgetStatus {
    if (!targets.enabled) return DownloadTrafficBudgetStatus()
    return try {
        val usage = DownloadBodyStats.local(context).budgetUsage(now)
        DownloadTrafficBudgetStatus(usage = usage, deferUntil = targets.resetAt(usage)?.takeIf { it > now })
    } catch (_: IOException) {
        DownloadTrafficBudgetStatus(unavailable = true)
    } catch (_: SecurityException) {
        DownloadTrafficBudgetStatus(unavailable = true)
    }
}

/** Known HLS/DASH have separate bodies and no byte meter. Unknown manifests are covered at admission. */
internal fun DownloadItem.isSubjectToHttpTarget(): Boolean =
    !json.optBoolean("hls") && !json.optBoolean("adaptiveDash") && !json.optBoolean(DOWNLOAD_FTPS_SOURCE)

internal fun List<DownloadItem>.filteredForHttpTarget(status: DownloadTrafficBudgetStatus): List<DownloadItem> =
    if (status.deferUntil == null) this else filterNot(DownloadItem::isSubjectToHttpTarget)
