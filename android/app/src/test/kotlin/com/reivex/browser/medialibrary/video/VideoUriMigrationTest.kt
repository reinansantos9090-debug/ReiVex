package com.reivex.browser.medialibrary.video

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VideoUriMigrationTest {
    private val old = Uri.parse("content://documents/tree/folder/document/old")
    private val new = Uri.parse("content://documents/tree/folder/document/new")

    @Test fun renameKeepsResumeHistoryAndMarkers() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = VideoPlayerPreferences(context)
        val history = VideoPlaybackHistory(context)
        val markers = VideoBookmarkStore(context)
        prefs.savePosition(old, 12_000)
        history.record(old)
        markers.save(old, listOf(VideoBookmark(10_000, "Cena")))
        markers.saveRange(old, VideoMarkerKind.OPENING, VideoMarkerRange(1000, 2000))

        prefs.migratePosition(old, new)
        history.migrateUri(old, new)
        markers.migrateUri(old, new)

        val catalog = listOf(requireNotNull(LocalVideoCatalog.parse("Show - 1.mp4", "video/mp4", new, null)))
        assertEquals(12_000L, prefs.position(new))
        assertEquals(0L, prefs.position(old))
        assertEquals(catalog, history.recent(catalog))
        assertEquals(listOf(VideoBookmark(10_000, "Cena")), markers.read(new))
        assertEquals(VideoMarkerRange(1000, 2000), markers.range(new, VideoMarkerKind.OPENING))
        assertTrue(markers.read(old).isEmpty())
    }
}
