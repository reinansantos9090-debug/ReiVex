package com.reivex.browser.downloads

import android.net.Uri
import com.reivex.browser.medialibrary.video.LocalVideo
import com.reivex.browser.medialibrary.video.LocalVideoCatalog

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
        private val playableStates = setOf("QUEUED", "DOWNLOADING", "WAITING", "VERIFYING", "SAVING", "PAUSED")
    }
}

internal fun buildVideoDownloadIndex(
    snapshots: List<DownloadItem>,
    completedUri: (DownloadItem) -> Uri?,
    partialUri: (DownloadItem) -> Uri?,
): List<VideoDownloadIndexRow> {
    val completed = uniqueLibraryOutputs(snapshots, { it.state == "COMPLETE" }, { it.output })
    val partial = snapshots.filter(::isVisiblePartialVideo)
    return (completed + partial).mapNotNull { item ->
        if (FileLibraryCategory.classify(item.mime, item.name) != FileLibraryCategory.VIDEOS) return@mapNotNull null
        val uri = (if (item.state == "COMPLETE") completedUri(item) else partialUri(item))
            ?: return@mapNotNull null
        val video = LocalVideoCatalog.parse(item.name, item.mime, uri,
            item.total.takeIf { it >= 0L } ?: item.bytes.takeIf { item.state == "COMPLETE" && it >= 0L })
            ?.copy(stableId = "download:${item.id}") ?: return@mapNotNull null
        VideoDownloadIndexRow(item.id, video, item.state,
            downloadVideoProgress(item.confirmedVideoBytes(), item.total), item.json.optLong("created"))
    }.distinctBy { it.downloadId }
}

private val videoLibraryVisiblePartialStates = setOf(
    "DOWNLOADING", "WAITING", "VERIFYING", "SAVING", "PAUSED", "ERROR",
)

private fun isVisiblePartialVideo(item: DownloadItem): Boolean {
    if (item.json.hasReviewedRemoteMarker() || item.json.blocksVerifiedMetalinkPartialAccess()) return false
    if (item.state != "QUEUED") return item.state in videoLibraryVisiblePartialStates
    // A worker stop can put an already-started download back in the queue. Keep its
    // stable row, but don't catalog an untouched task, stale generation, or discarded output.
    return !item.json.optBoolean("restart") && !item.json.optBoolean("transferCleanupPending") &&
        (item.bytes > 0L || SparseHttpCheckpoint.canKeep(item.json))
}

/** Use sparse, synced progress as well as the contiguous prefix, never a stale generation. */
internal fun DownloadItem.confirmedVideoBytes(): Long =
    if (json.optLong("progressiveRangesGeneration", -1L) == generation) {
        maxOf(0L, bytes, json.optLong("episodeCommittedBytes"))
    } else bytes.coerceAtLeast(0L)

internal fun downloadVideoProgress(bytes: Long, total: Long): Float? =
    if (total <= 0L) null else (bytes.coerceIn(0L, total).toDouble() / total).toFloat()

internal fun localProgressiveUnavailableMessage(reason: ProgressiveUnavailableReason?): String = when (reason) {
    ProgressiveUnavailableReason.INDEX_NOT_AT_START, ProgressiveUnavailableReason.INDEX_TOO_LARGE ->
        "O índice do vídeo ainda não está disponível. Aguarde o download."
    ProgressiveUnavailableReason.ADAPTIVE_MANIFEST, ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED ->
        "Este formato só pode ser aberto após o download."
    ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE -> "Esta pasta não permite reproduzir enquanto baixa."
    ProgressiveUnavailableReason.CODEC_UNAVAILABLE -> "Não há um decodificador compatível neste aparelho."
    ProgressiveUnavailableReason.PAUSED ->
        "O download está pausado. Você pode voltar a um trecho já baixado."
    ProgressiveUnavailableReason.READ_TIMEOUT ->
        "Ainda aguardando este trecho. Você pode voltar a uma parte já baixada."
    ProgressiveUnavailableReason.FAILED, ProgressiveUnavailableReason.CANCELLED -> "O download foi interrompido."
    else -> "Aguarde o download receber dados suficientes para começar a reprodução."
}
