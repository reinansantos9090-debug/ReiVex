package com.reivex.browser.downloads

import android.net.Uri
import com.reivex.browser.medialibrary.video.LocalVideo
import com.reivex.browser.medialibrary.video.LocalVideoCatalog
import org.json.JSONObject

/**
 * Read-only projection shared by the video library and its player. Transfer snapshots do
 * not expose request data or double as readable files. One logical identity is retained
 * when the engine publishes a different URI for the finished output.
 */
internal data class VideoDownloadIndexRow(
    val downloadId: String,
    val video: LocalVideo,
    val state: String,
    val progress: Float?,
    val createdAt: Long,
) {
    val isComplete: Boolean get() = state in setOf("COMPLETE", "READY", "SAVED")
    fun canOpen(partialReady: Boolean): Boolean = isComplete || partialReady && state in playableStates

    companion object {
        private val playableStates = setOf("DOWNLOADING", "WAITING", "VERIFYING", "SAVING", "PAUSED")
    }
}

internal fun buildVideoDownloadIndex(
    snapshots: List<DownloadItem>,
    completedUri: (DownloadItem) -> Uri?,
    partialUri: (DownloadItem) -> Uri?,
): List<VideoDownloadIndexRow> {
    val completed = uniqueLibraryOutputs(snapshots, { it.state == "COMPLETE" }, { it.output })
    val partial = snapshots.filter { it.state == "QUEUED" || it.state in videoLibraryVisiblePartialStates }
    return (completed + partial).mapNotNull { item ->
        if (FileLibraryCategory.classify(item.mime, item.name) != FileLibraryCategory.VIDEOS) return@mapNotNull null
        // Queue recovery may change DOWNLOADING to QUEUED without discarding the
        // partial. Keep that row visible, but do not imply that it is playable.
        val committedWhileQueued = if (item.state == "QUEUED")
            queuedVideoCheckpointBytes(item) ?: return@mapNotNull null
        else null
        val uri = (if (item.state == "COMPLETE") completedUri(item) else partialUri(item))
            ?: return@mapNotNull null
        val video = LocalVideoCatalog.parse(item.name, item.mime, uri,
            item.total.takeIf { it >= 0L } ?: item.bytes.takeIf { item.state == "COMPLETE" && it >= 0L })
            ?.copy(stableId = "download:${item.id}") ?: return@mapNotNull null
        VideoDownloadIndexRow(item.id, video, item.state,
            downloadVideoProgress(committedWhileQueued ?:
                item.json.optLong("episodeCommittedBytes", item.bytes).coerceAtLeast(item.bytes), item.total),
            item.json.optLong("created"))
    }.distinctBy { it.downloadId }
}

private val videoLibraryVisiblePartialStates = setOf(
    "DOWNLOADING", "WAITING", "VERIFYING", "SAVING", "PAUSED", "ERROR", "CORRUPT",
)

/** The engine records these ranges after sync. Visibility only; no filesystem checks or playback. */
private fun queuedVideoCheckpointBytes(item: DownloadItem): Long? {
    val json = item.json
    if (json.optBoolean("restart") || json.optBoolean("transferCleanupPending") ||
        json.optBoolean("hls") || json.optBoolean("adaptiveDash")
    ) return null
    val generation = json.checkpointLong("generation")?.takeIf { it >= 0L } ?: return null
    if (json.checkpointLong("progressiveRangesGeneration") != generation) return null
    val committed = json.optJSONArray("progressiveRanges") ?: return null
    if (committed.length() !in 1..DownloadSegmentDetailsPolicy.MAX_INPUT_RANGES) return null

    val knownTotal = item.total.takeIf { it > 0L }
    var previousEnd = 0L
    var bytes = 0L
    for (index in 0 until committed.length()) {
        val part = committed.optJSONObject(index) ?: return null
        val start = part.checkpointLong("start") ?: return null
        val end = part.checkpointLong("end") ?: return null
        if (start < previousEnd || end <= start || (knownTotal != null && end > knownTotal)) return null
        // Sorted, non-overlapping ranges ensure that the sum cannot exceed the last end.
        bytes += end - start
        previousEnd = end
    }
    return bytes.takeIf { it > 0L }
}

private fun JSONObject.checkpointLong(key: String): Long? = when (val value = opt(key)) {
    is Long -> value
    is Int -> value.toLong()
    else -> null
}

internal fun downloadVideoProgress(bytes: Long, total: Long): Float? =
    if (total <= 0L) null else (bytes.coerceIn(0L, total).toDouble() / total).toFloat()

internal fun localProgressiveUnavailableMessage(reason: ProgressiveUnavailableReason?): String = when (reason) {
    ProgressiveUnavailableReason.INDEX_NOT_AT_START, ProgressiveUnavailableReason.INDEX_TOO_LARGE ->
        "O índice do vídeo ainda não está disponível. Aguarde o download."
    ProgressiveUnavailableReason.ADAPTIVE_MANIFEST, ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED ->
        "Este formato só pode ser aberto após o download."
    ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE -> "Esta pasta não permite reproduzir enquanto baixa."
    ProgressiveUnavailableReason.READ_UNAVAILABLE -> "Os dados do vídeo não puderam ser lidos agora. Tente reproduzir novamente."
    ProgressiveUnavailableReason.CODEC_UNAVAILABLE -> "Não há um decodificador compatível neste aparelho."
    ProgressiveUnavailableReason.PAUSED -> "Retome o download para continuar."
    ProgressiveUnavailableReason.FAILED, ProgressiveUnavailableReason.CANCELLED -> "O download foi interrompido."
    else -> "Aguarde o download receber dados suficientes para começar a reprodução."
}
