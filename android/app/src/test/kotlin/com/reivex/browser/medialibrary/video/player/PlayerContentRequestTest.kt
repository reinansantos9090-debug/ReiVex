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

    @org.junit.Test fun subtitlesStayWithTheirOwnEpisodeOnSelectionChange() {
        val first = "content://local.test/video/1"
        val second = "content://local.test/video/2"
        val foreign = "content://local.test/video/3"
        val a = PlayerSubtitleContent("content://local.test/subtitle/1", "text/vtt", videoContentUri = first)
        val b = PlayerSubtitleContent("content://local.test/subtitle/2", "text/vtt", videoContentUri = second)
        val c = PlayerSubtitleContent("content://local.test/subtitle/3", "text/vtt", videoContentUri = foreign)
        val request = PlayerContentRequest(second, listOf(PlayerContentItem(first, "1"), PlayerContentItem(second, "2")),
            listOf(a, b, c))
        org.junit.Assert.assertEquals(listOf(a, b), request.normalized()?.subtitles)
    }
}
