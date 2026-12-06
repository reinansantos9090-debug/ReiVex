package com.reivex.browser.downloads

import android.content.Context
import org.json.JSONObject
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
    !json.optBoolean("hls") && !json.optBoolean("adaptiveDash") && !json.hasReviewedRemoteMarker()

internal fun List<DownloadItem>.filteredForHttpTarget(status: DownloadTrafficBudgetStatus): List<DownloadItem> =
    if (status.deferUntil == null) this else filterNot(DownloadItem::isSubjectToHttpTarget)

internal const val DOWNLOAD_HTTP_TARGET_HOLD_ACTIVE = "downloads.body_budget_hold_active"

/** The scheduler is the only reader of the live meter for this guard. */
internal class DownloadActiveHttpTarget {
    private data class Reached(val elapsedAt: Long, val until: Long)
    @Volatile private var reached: Reached? = null

    fun update(enabled: Boolean, status: DownloadTrafficBudgetStatus, elapsedAt: Long) {
        reached = status.deferUntil?.takeIf { enabled && !status.unavailable }?.let { Reached(elapsedAt, it) }
    }

    fun shouldHold(elapsed: Long, wall: () -> Long = System::currentTimeMillis): Boolean {
        val sample = reached ?: return false
        return elapsed - sample.elapsedAt in 0L..2_500L && sample.until > wall()
    }
}

/** Only a synced prefix of a proven, still-owned contiguous response may be held. */
internal class DownloadHttpTargetCheckpoint private constructor(
    private val generation: Long, private val signature: String, private val transferUri: String,
    private val destination: String, private val total: Long, private val validator: String,
    private val resource: String,
) {
    fun canHold(count: Long): Boolean = count in 1L until total

    fun stillOwns(row: JSONObject): Boolean =
        row.optLong("generation") == generation && row.optString("signature") == signature &&
            row.optString("transferUri") == transferUri && row.optString("destination") == destination &&
            row.optLong("total") == total && row.optString("validator") == validator &&
            row.optString("rangeFallbackResource") == resource && !row.optBoolean("restart") &&
            !row.has(SPARSE_HTTP_CHECKPOINT) && !row.has("playerCapture") &&
            !row.optBoolean("hls") && !row.optBoolean("adaptiveDash") && !row.hasReviewedRemoteMarker()

    // The caller has already synced the open destination. Never turn a user pause into auto-resume.
    fun commit(row: JSONObject, count: Long): Boolean {
        if (!canHold(count) || !stillOwns(row) || row.optLong("bytes") > count) return false
        val state = row.optString("state")
        if (state != "DOWNLOADING" && state != "PAUSED") return false
        row.put("bytes", count).put("speed", 0)
        if (state == "DOWNLOADING") row.put("state", "QUEUED")
            .put("message", "Aguardando a próxima janela da meta de tráfego HTTP.")
        return true
    }

    companion object {
        fun forResponse(
            ordinaryLocalSingleStream: Boolean, status: Int, endExclusive: Long?, total: Long,
            validator: String?, resource: String?, item: DownloadItem,
        ): DownloadHttpTargetCheckpoint? {
            if (!ordinaryLocalSingleStream || status != 206 || total <= 0L || endExclusive != total ||
                !RangeFallbackCheckpoint.strong(validator) || resource.isNullOrBlank()) return null
            val row = item.json
            val signature = row.optString("signature").takeIf(String::isNotBlank) ?: return null
            return DownloadHttpTargetCheckpoint(item.generation, signature, row.optString("transferUri"),
                row.optString("destination"), total, requireNotNull(validator), resource)
        }
    }
}
