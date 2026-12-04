package com.reivex.browser.medialibrary.video.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerContentRequestTest {
    @Test
    fun contentBoundaryAcceptsOnlyLocalProviderUris() {
        assertTrue(isLocalPlayerContentUri("content://media/external/video/42"))
        assertFalse(isLocalPlayerContentUri("https://example.test/movie.mp4"))
        assertFalse(isLocalPlayerContentUri("file:///storage/emulated/0/movie.mp4"))
        assertFalse(isLocalPlayerContentUri("content:///video/42"))
        assertFalse(isLocalPlayerContentUri("content://media/video/42#fragment"))
    }

    @Test
    fun requestKeepsTheSelectedContentAndFiltersUntrustedQueueEntries() {
        val selected = PlayerContentItem("content://media/video/2", "Episode 2", "video/mp4")
        val request = PlayerContentRequest(
            selectedContentUri = selected.contentUri,
            items = listOf(
                PlayerContentItem("https://example.test/stream", "Remote"),
                selected,
                selected.copy(title = "duplicate"),
            ),
            subtitles = listOf(
                PlayerSubtitleContent("https://example.test/caption.srt", "application/x-subrip"),
                PlayerSubtitleContent("content://media/file/8", "application/x-subrip"),
            ),
        ).normalized()

        assertNotNull(request)
        assertEquals(selected.contentUri, request?.selectedContentUri)
        assertEquals(listOf(selected), request?.items)
        assertEquals(listOf("content://media/file/8"), request?.subtitles?.map { it.contentUri })
    }

    @Test
    fun requestWithoutAPlayableSelectedItemIsRejected() {
        assertNull(
            PlayerContentRequest(
                selectedContentUri = "https://example.test/movie.mp4",
                items = listOf(PlayerContentItem("content://media/video/1", "Episode")),
            ).normalized(),
        )
    }
}
