package com.reivex.browser.medialibrary.video

import android.net.Uri

private val directDownloadId = Regex("[a-f0-9-]{36}")

internal fun Uri.isProgressivePlaybackUri(packageName: String): Boolean =
    scheme == "content" && authority == "$packageName.downloads" &&
        pathSegments.firstOrNull()?.let { it == "torrent" || directDownloadId.matches(it) } == true

internal class ProgressivePlayerStall(val uri: Uri, val httpBaselineBytes: Long)

/** The latest rendered/ready position is safer to restore than an unresolved seek target. */
internal class VideoReadyBookmark {
    private var uri: Uri? = null
    private var readyPositionMs = 0L

    fun record(uri: Uri, positionMs: Long) {
        this.uri = uri
        readyPositionMs = positionMs.coerceAtLeast(0L)
    }

    fun clear() {
        uri = null
        readyPositionMs = 0L
    }

    fun positionFor(uri: Uri, currentPositionMs: Long, awaitingProgressiveData: Boolean): Long? =
        if (!awaitingProgressiveData) currentPositionMs else readyPositionMs.takeIf { this.uri == uri }
}
