package com.reivex.browser.downloads

import android.net.Uri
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
}
