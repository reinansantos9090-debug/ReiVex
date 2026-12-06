package com.reivex.browser.downloads

import android.net.Uri
import com.reivex.browser.medialibrary.video.ProgressiveReadRecovery
import com.reivex.browser.medialibrary.video.VideoReadyBookmark
import com.reivex.browser.medialibrary.video.progressiveReadRecovery
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VideoDownloadIndexTest {
    private val pendingUri = Uri.parse("content://com.reivex.browser.downloads/progressive/test")
    private val finalUri = Uri.parse("content://media/external/downloads/12")

    private fun item(state: String, id: String = "entry", name: String = "Anime - 01.mp4",
        total: Long = 400, bytes: Long = 100, output: String = "",
    ) = DownloadItem(JSONObject().put("id", id).put("name", name).put("state", state)
        .put("total", total).put("bytes", bytes).put("output", output))

    @Test fun publicationKeepsIdentityAndOnlyChangesAvailableSource() {
        val partial = buildVideoDownloadIndex(listOf(item("DOWNLOADING")), { finalUri }, { pendingUri }).single()
        val completed = buildVideoDownloadIndex(listOf(item("COMPLETE", bytes = 400, output = finalUri.toString())),
            { finalUri }, { pendingUri }).single()
        assertEquals(0.25f, partial.progress)
        assertEquals(partial.video.stableId, completed.video.stableId)
        assertNotEquals(partial.video.uri, completed.video.uri)
        assertFalse(partial.canOpen(false))
        assertTrue(partial.canOpen(true))
        assertFalse(partial.isComplete)
        assertTrue(completed.canOpen(false))
    }

    @Test fun activeRowsDoNotInventTotalsOrCatalogUnstartedNonVideoOrCanceledJobs() {
        val entries = buildVideoDownloadIndex(listOf(item("DOWNLOADING", total = -1),
            item("QUEUED", id = "queued", bytes = 0), item("DOWNLOADING", id = "audio", name = "audio.mp3"),
            item("CANCELLED", id = "canceled")), { finalUri }, { pendingUri })
        assertEquals("entry", entries.single().downloadId)
        assertNull(entries.single().progress)
    }

    @Test fun requeueAfterWorkerStopKeepsThePartialVideoAvailableAfterReopen() {
        val active = buildVideoDownloadIndex(listOf(item("DOWNLOADING")), { null }, { pendingUri }).single()
        val requeued = buildVideoDownloadIndex(listOf(item("QUEUED")), { null }, { pendingUri }).single()
        assertEquals(active.video.stableId, requeued.video.stableId)
        assertEquals(active.video.uri, requeued.video.uri)
        assertEquals(active.progress, requeued.progress)
        assertEquals("QUEUED", requeued.state)
        assertTrue(requeued.canOpen(true))
        assertFalse(requeued.canOpen(false))
    }

    @Test fun queuedVideosDoNotReappearWhenTheirOutputCannotBeReused() {
        val restart = item("QUEUED", id = "restart").also { it.json.put("restart", true) }
        val cleanup = item("QUEUED", id = "cleanup").also { it.json.put("transferCleanupPending", true) }
        val metalink = item("QUEUED", id = "metalink").also { it.json.put(METALINK_PRIVATE_OWNER, 0L) }
        val oldGeneration = item("QUEUED", id = "oldprogress", bytes = 0).also {
            it.json.put("generation", 2).put("progressiveRangesGeneration", 1)
                .put("episodeCommittedBytes", 100)
        }
        val rows = buildVideoDownloadIndex(
            listOf(restart, cleanup, metalink, oldGeneration, item("CORRUPT"), item("CANCELLED")),
            { null }, { pendingUri },
        )
        assertTrue(rows.isEmpty())
        assertEquals(0L, oldGeneration.confirmedVideoBytes())
    }

    @Test fun sparseProgressCanUnstallPlaybackEvenIfThePrefixHasNotGrown() {
        val active = item("DOWNLOADING").also {
            it.json.put("generation", 3).put("progressiveRangesGeneration", 3).put("episodeCommittedBytes", 180)
        }
        assertEquals(
            ProgressiveReadRecovery.RETRY,
            progressiveReadRecovery(true, active.state, active.confirmedVideoBytes(), 100L,
                setOf("COMPLETE"), setOf("ERROR", "CORRUPT", "CANCELLED")),
        )
        assertEquals(0.45f, buildVideoDownloadIndex(listOf(active), { null }, { pendingUri }).single().progress)
    }

    @Test fun stalledSeekDoesNotReplaceTheLastReadyResumePosition() {
        val bookmark = VideoReadyBookmark()
        assertNull(bookmark.positionFor(pendingUri, 60_000L, awaitingProgressiveData = true))
        bookmark.record(pendingUri, 12_000L)
        assertEquals(12_000L, bookmark.positionFor(pendingUri, 60_000L, awaitingProgressiveData = true))
        assertEquals(65_000L, bookmark.positionFor(pendingUri, 65_000L, awaitingProgressiveData = false))
        assertNull(bookmark.positionFor(finalUri, 60_000L, awaitingProgressiveData = true))
        bookmark.clear()
        assertNull(bookmark.positionFor(pendingUri, 60_000L, awaitingProgressiveData = true))
    }

    @Test fun temporaryWaitIsNotPresentedAsAPauseOrStorageIncompatibility() {
        val wait = localProgressiveUnavailableMessage(ProgressiveUnavailableReason.READ_TIMEOUT)
        assertTrue(wait.contains("aguardando"))
        assertNotEquals(wait, localProgressiveUnavailableMessage(ProgressiveUnavailableReason.PAUSED))
        assertNotEquals(wait, localProgressiveUnavailableMessage(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE))
    }
}
