package com.reivex.browser.downloads

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal enum class TransferBucket(val label: String) {
    RUNNING("Em andamento"),
    WAITING("Na fila e em espera"),
    RETRYING("Nova tentativa automática"),
    PAUSED("Pausados"),
    ATTENTION("Com falha");

    companion object {
        fun from(state: String, nextAttempt: Long): TransferBucket? = when (state) {
            "DOWNLOADING", "VERIFYING", "SAVING" -> RUNNING
            "QUEUED" -> WAITING
            "WAITING" -> if (nextAttempt > 0) RETRYING else WAITING
            "PAUSED" -> PAUSED
            "ERROR", "CORRUPT" -> ATTENTION
            else -> null
        }
    }
}

/** User-set start, not a retry deadline. Paused items retain their schedule. */
internal fun scheduledTransferStart(state: String, earliestStart: Long, now: Long): Long? =
    when (state) {
        "QUEUED", "WAITING", "PAUSED" -> earliestStart.takeIf { it > now && it > 0L }
        else -> null
    }

internal enum class TransferQueueAction(val command: String, val label: String, val bulkLabel: String) {
    PAUSE("pause", "Pausar", "Pausar fila"),
    RESUME("resume", "Retomar", "Retomar pausados"),
    RETRY("resume", "Tentar novamente", "Retentar falhas");

    fun accepts(state: String?): Boolean = when (this) {
        PAUSE -> state == "QUEUED" || state == "WAITING" || state == "DOWNLOADING" || state == "VERIFYING"
        RESUME -> state == "PAUSED"
        RETRY -> state == "ERROR"
    }

    fun applied(state: String?): Boolean = when (this) {
        PAUSE -> state == "PAUSED"
        RESUME, RETRY -> state in setOf("QUEUED", "WAITING", "DOWNLOADING", "VERIFYING", "SAVING", "COMPLETE")
    }
}

internal data class TransferQueueResult(
    val changed: Int,
    val skipped: Int,
    val failed: Int,
    val schedulingAttempted: Boolean,
    val schedulingFailed: Boolean,
)

/**
 * Existing store mutations are atomic per download, not across the queue. Re-read each
 * target before calling the store and verify the observed transition afterward. Do not
 * issue the scheduler request once per item or replay a partial failure automatically.
 */
internal suspend fun applyTransferQueueAction(
    ids: List<String>,
    action: TransferQueueAction,
    state: (String) -> String?,
    control: (String, String) -> Unit,
    schedule: suspend () -> Unit,
): TransferQueueResult {
    var changed = 0
    var skipped = 0
    var failed = 0
    var needsScheduling = false
    for (id in ids.distinct()) {
        var issued = false
        try {
            if (!action.accepts(state(id))) {
                skipped++
                continue
            }
            control(id, action.command)
            issued = true
            if (action.applied(state(id))) {
                changed++
                needsScheduling = needsScheduling || action != TransferQueueAction.PAUSE
            } else {
                // The engine or another UI may have moved or removed this item.
                skipped++
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed++
            // A successful mutation whose verification failed might still need a wake.
            needsScheduling = needsScheduling || (issued && action != TransferQueueAction.PAUSE)
        }
    }
    var schedulingFailed = false
    if (needsScheduling) {
        try {
            schedule()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            schedulingFailed = true
        }
    }
    return TransferQueueResult(changed, skipped, failed, needsScheduling, schedulingFailed)
}

internal fun addTransferSpeed(total: Long, state: String, measuredBytesPerSecond: Long): Long {
    if (state != "DOWNLOADING" || measuredBytesPerSecond <= 0L) return total
    return total + measuredBytesPerSecond.coerceAtMost(Long.MAX_VALUE - total)
}

/** Resume clears nextAttempt in DownloadStore. Do not offer a shortcut around a
 * pending automatic retry or a last recorded server throttling deadline. */
internal fun transferRetryGuardUntil(state: String, nextAttempt: Long, lastHttpStatus: Int): Long =
    if (state == "PAUSED" || (state == "ERROR" && (lastHttpStatus == 429 || lastHttpStatus == 503))) {
        nextAttempt.coerceAtLeast(0L)
    } else 0L

/** Immutable identity of a reviewed terminal failure, never a decrypted request. */
internal data class ReviewedTransferRetry private constructor(
    val id: String,
    private val queueId: String,
    private val generation: Long,
    private val revision: String,
) {
    fun matches(row: JSONObject, now: Long): Boolean = from(row, now) == this

    companion object {
        fun from(row: JSONObject, now: Long): ReviewedTransferRetry? {
            val state = row.optString("state")
            val status = row.optInt("lastHttpStatus", -1)
            if (!TransferQueueAction.RETRY.accepts(state) ||
                row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) ||
                row.optBoolean("transferCleanupPending") ||
                downloadCardAction(state, status) == DownloadCardAction.RENEW_LINK
            ) return null
            val next = row.optLong("nextAttempt")
            val deadline = row.optLong(DOWNLOAD_SERVER_RETRY_UNTIL)
            if (maxOf(transferRetryGuardUntil(state, next, status),
                    protectedDownloadRetryUntil(state, next, status, deadline)) > now) return null
            val id = row.optString("id").takeIf(String::isNotBlank) ?: return null
            val generation = row.optLong("generation").takeIf { it >= 0L } ?: return null
            val sealed = (row.opt("secret") as? String)?.takeIf(String::isNotBlank) ?: return null
            // A later failure in the same generation gets a new occurrence. Notification
            // acknowledgement changes only the final flag. Older rows still have a stable
            // snapshot until the engine records a new failure and issues its first occurrence.
            val occurrence = row.optString(DownloadFailureNoticeSession.ROW_KEY).substringBeforeLast('|')
            val tuple = JSONArray().put(sealed).put(row.optString("signature"))
                .put(row.optString("destination")).put(row.optString("expectedHash"))
                .put(row.optString("hashType")).put(occurrence)
                .put(row.optString(DOWNLOAD_RETRY_HISTORY)).put(row.optInt("attempts"))
                .put(status).put(next).put(deadline)
            return ReviewedTransferRetry(id, row.downloadQueueGroupId(), generation,
                DownloadStore.digest(tuple.toString().toByteArray(Charsets.UTF_8)))
        }
    }
}

/** Count only acknowledged database writes; do not infer success from a scheduler-owned state. */
internal suspend fun applyReviewedTransferRetries(
    targets: List<ReviewedTransferRetry>,
    retry: (ReviewedTransferRetry) -> Boolean,
    schedule: suspend () -> Unit,
): TransferQueueResult {
    var changed = 0
    var skipped = 0
    var failed = 0
    for (target in targets.distinctBy { it.id }) {
        try {
            if (retry(target)) changed++ else skipped++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed++
        }
    }
    var schedulingFailed = false
    if (changed > 0) {
        try {
            schedule()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            schedulingFailed = true
        }
    }
    return TransferQueueResult(changed, skipped, failed, changed > 0, schedulingFailed)
}
