package com.reivex.browser.downloads

import org.json.JSONObject

internal data class DownloadBatchEdit(
    /** null keeps the original; empty explicitly selects Downloads/ReiVex. */
    val destination: String? = null,
    val priority: DownloadQueuePriority? = null,
    val rateKiB: Int? = null,
    val connections: Int? = null,
    val earliestStart: Long? = null,
    val queueId: String? = null,
) {
    val hasChanges: Boolean get() = destination != null || priority != null || rateKiB != null ||
        connections != null || earliestStart != null || queueId != null
}

internal data class DownloadBatchEditTarget(
    val id: String, val generation: Long, val signature: String, val groupId: String, val state: String,
) {
    fun matches(row: JSONObject): Boolean =
        row.optString("state") == state && row.optLong("generation") == generation &&
            row.optString("signature") == signature && row.downloadQueueGroupId() == groupId

    companion object {
        fun of(item: DownloadItem) =
            DownloadBatchEditTarget(item.id, item.generation, item.json.optString("signature"), item.queueGroupId, item.state)
    }
}

internal data class DownloadBatchEditResult(val changed: Int, val unchanged: Int, val rejected: Int)

/** Folder edits are never a request to migrate or discard a transfer. */
internal fun canBatchChangeDownloadFolder(row: JSONObject): Boolean =
    canMoveDownloadInBatch(row.optString("state")) && row.optLong("bytes") == 0L &&
        row.optString("transferUri").isBlank() && row.optString("output").isBlank() &&
        !row.optBoolean("transferCleanupPending") && !row.has(SPARSE_HTTP_CHECKPOINT)

/** Other fields cannot reset retries, pause/active state, transfer generation, or the source. */
internal fun applyDownloadBatchEdit(row: JSONObject, edit: DownloadBatchEdit): Boolean {
    var changed = false
    fun update(key: String, next: Any, previous: Any) {
        if (next != previous) {
            row.put(key, next)
            changed = true
        }
    }
    fun optionalOverride(key: String, value: Int) {
        if (row.optInt(key) != value) {
            if (value == 0) row.remove(key) else row.put(key, value)
            changed = true
        }
    }
    edit.destination?.let { update("destination", it, row.optString("destination")) }
    edit.priority?.let { update("priority", it.rank, DownloadQueuePriority.fromRank(row.optInt("priority")).rank) }
    edit.rateKiB?.let { optionalOverride(DOWNLOAD_ITEM_RATE, it) }
    edit.connections?.let { optionalOverride(DOWNLOAD_ITEM_CONNECTIONS, it) }
    edit.earliestStart?.let { update("earliestStart", it, row.optLong("earliestStart")) }
    edit.queueId?.let { update(DOWNLOAD_QUEUE_GROUP_ID, it, row.downloadQueueGroupId()) }
    return changed
}

internal const val DOWNLOAD_QUEUE_MANUAL_TIE = "queuePlacementTie"

internal enum class DownloadQueueMove(val label: String) {
    UP("Subir um"), DOWN("Descer um"), FIRST("Mover para o topo"), LAST("Mover para o final"),
}

internal data class DownloadQueueOrderSlot(val addedAt: Long, val tie: Long)
internal data class DownloadQueueOrderEdit(val id: String, val slot: DownloadQueueOrderSlot)

/**
 * Re-assign the existing slot values inside one queue and priority; other
 * groups retain their timestamps. Preserve order of peers not being moved.
 */
internal fun manuallyReorderDownloadSlots(
    ordered: List<Pair<String, DownloadQueueOrderSlot>>, id: String, move: DownloadQueueMove,
): List<DownloadQueueOrderEdit> {
    val from = ordered.indexOfFirst { it.first == id }
    if (from < 0) return emptyList()
    val to = when (move) {
        DownloadQueueMove.UP -> (from - 1).coerceAtLeast(0)
        DownloadQueueMove.DOWN -> (from + 1).coerceAtMost(ordered.lastIndex)
        DownloadQueueMove.FIRST -> 0
        DownloadQueueMove.LAST -> ordered.lastIndex
    }
    if (from == to) return emptyList()

    // Equal timestamps can come from one bulk insertion. Ensure they are
    // assigned explicit tiebreakers even just outside the affected interval.
    var first = minOf(from, to)
    var last = maxOf(from, to)
    while (first > 0 && ordered[first - 1].second.addedAt == ordered[first].second.addedAt) first--
    while (last < ordered.lastIndex && ordered[last + 1].second.addedAt == ordered[last].second.addedAt) last++
    val reordered = ordered.subList(first, last + 1).map { it.first }.toMutableList()
    reordered.add(to - first, reordered.removeAt(from - first))
    return (first..last).map { index ->
        DownloadQueueOrderEdit(reordered[index - first], DownloadQueueOrderSlot(ordered[index].second.addedAt, index.toLong() + 1))
    }
}
