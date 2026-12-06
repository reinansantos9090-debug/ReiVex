package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Display only an exact hostname, retaining only a hash of the already-sealed request as its revision. */
internal data class TransferHostPauseTarget(
    val id: String,
    val generation: Long,
    val requestFingerprint: String,
)
internal data class TransferHostPauseChoice(val host: String, val targets: List<TransferHostPauseTarget>)

internal object TransferHostPausePolicy {
    private fun canPause(row: JSONObject, queueId: String): Boolean =
        row.downloadQueueGroupId() == queueId &&
            !row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
            !row.optBoolean(DOWNLOAD_WEBDAV_SOURCE) &&
            !row.optBoolean("hls") && !row.optBoolean("adaptiveDash") && !row.has("playerCapture") &&
            TransferQueueAction.PAUSE.accepts(row.optString("state"))

    private fun requestFingerprint(row: JSONObject): String? = (row.opt("secret") as? String)
        ?.takeIf { it.isNotBlank() }
        ?.let { DownloadStore.digest(it.toByteArray(Charsets.UTF_8)) }

    internal fun host(payload: JSONObject): String? {
        // Only demonstrably independent, non-session requests. Legacy and malformed bindings fail closed.
        if (payload.opt("browserProfileBound") != false ||
            payload.optString("workspaceId") != DEFAULT_BROWSER_PROFILE_ID ||
            payload.optJSONObject("headers")?.length() != 0 ||
            payload.has(DOWNLOAD_WEBDAV_SCOPE) || payload.has("metalinkSources")) return null
        val url = (payload.opt("url") as? String)?.takeIf { it.length in 1..16_384 } ?: return null
        val parsed = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return null
        return DownloadDomainRatePolicy.canonicalHost(parsed.host)
    }

    /** Call off main and only for the explicitly opened queue/list. Do not retain decoded requests. */
    fun choices(
        rows: List<DownloadItem>,
        queueId: String,
        openRequest: (DownloadItem) -> JSONObject,
        checkActive: () -> Unit = {},
    ): List<TransferHostPauseChoice> {
        val choices = sortedMapOf<String, MutableList<TransferHostPauseTarget>>()
        val seen = hashSetOf<String>()
        for (item in rows) {
            checkActive()
            if (!canPause(item.json, queueId)) continue
            val id = item.json.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (!seen.add(id)) continue
            val fingerprint = requestFingerprint(item.json) ?: continue
            val decoded = try {
                openRequest(item)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A missing key or malformed request must not fall back to old diagnostics.
                continue
            }
            val host = host(decoded) ?: continue
            choices.getOrPut(host) { mutableListOf() } += TransferHostPauseTarget(id, item.generation, fingerprint)
        }
        return choices.map { (host, targets) -> TransferHostPauseChoice(host, targets.toList()) }
    }

    /** This is recomputed on the latest row inside the same transaction that writes PAUSED. */
    fun stillMatches(row: JSONObject, queueId: String, target: TransferHostPauseTarget): Boolean =
        canPause(row, queueId) &&
            row.optString("id") == target.id && row.optLong("generation") == target.generation &&
            requestFingerprint(row) == target.requestFingerprint
}

internal data class TransferHostPauseResult(val changed: Int, val skipped: Int, val failed: Int)

/** Apply exactly the displayed selection. The ordinary pause stays per-download and never schedules a wake. */
internal fun performTransferHostPause(
    queueId: String,
    targets: List<TransferHostPauseTarget>,
    pause: (String, TransferHostPauseTarget) -> Boolean,
): TransferHostPauseResult {
    var changed = 0
    var skipped = 0
    var failed = 0
    for (target in targets.distinctBy { it.id }) {
        try {
            if (pause(queueId, target)) changed++ else skipped++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed++
        }
    }
    return TransferHostPauseResult(changed, skipped, failed)
}
