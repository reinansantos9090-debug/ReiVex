package com.reivex.browser.downloads

import android.net.Uri
import org.json.JSONArray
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
            item("QUEUED", id = "queued"), item("DOWNLOADING", id = "audio", name = "audio.mp3"),
            item("CANCELLED", id = "canceled")), { finalUri }, { pendingUri })
        assertEquals("entry", entries.single().downloadId)
        assertNull(entries.single().progress)
    }
    private fun queuedWithRanges(total: Long = 400L): DownloadItem = item("QUEUED", bytes = 300L, total = total)
        .also { it.json.put("generation", 7L).put("progressiveRangesGeneration", 7L)
            .put("progressiveRanges", JSONArray()
                .put(JSONObject().put("start", 0L).put("end", 100L))
                .put(JSONObject().put("start", 200L).put("end", 250L))) }

    @Test fun recoveryKeepsTheSameVideoVisibleWithoutEnablingPlayback() {
        val queued = queuedWithRanges()
        val active = DownloadItem(JSONObject(queued.json.toString()).put("state", "DOWNLOADING"))
        val activeRow = buildVideoDownloadIndex(listOf(active), { finalUri }, { pendingUri }).single()
        val queuedRow = buildVideoDownloadIndex(listOf(queued), { finalUri }, { pendingUri }).single()
        assertEquals(activeRow.video.stableId, queuedRow.video.stableId)
        assertEquals("QUEUED", queuedRow.state)
        assertEquals(0.375f, queuedRow.progress)
        assertFalse(queuedRow.canOpen(true))
        assertFalse(queuedRow.isComplete)

        val unknown = buildVideoDownloadIndex(listOf(queuedWithRanges(total = -1L)), { finalUri }, { pendingUri }).single()
        assertNull(unknown.progress)
        assertFalse(unknown.canOpen(true))
    }

    @Test fun counterAloneAndRetiredOrMalformedCheckpointsCannotExposeAQueuedFile() {
        val rejected = listOf(
            item("QUEUED", bytes = 80L).apply { json.put("episodeCommittedBytes", 300L) },
            queuedWithRanges().apply { json.put("progressiveRangesGeneration", 6L) },
            queuedWithRanges().apply { json.put("progressiveRangesGeneration", "7") },
            queuedWithRanges().apply { json.put("restart", true) },
            queuedWithRanges().apply { json.put("transferCleanupPending", true) },
            queuedWithRanges(total = 175L),
            queuedWithRanges().apply {
                json.getJSONArray("progressiveRanges").getJSONObject(1).put("start", 65L)
            },
            queuedWithRanges().apply {
                json.getJSONArray("progressiveRanges").getJSONObject(0).put("end", 12.5)
            },
            queuedWithRanges().apply { json.put("name", "other.mp3").put("mime", "audio/mpeg") },
        )
        val rows = buildVideoDownloadIndex(rejected, { error("queued file must not use a published URI") },
            { error("invalid checkpoint must not use the partial URI") })
        assertTrue(rows.isEmpty())
        assertTrue(buildVideoDownloadIndex(listOf(queuedWithRanges()), { finalUri }, { null }).isEmpty())
    }
}
