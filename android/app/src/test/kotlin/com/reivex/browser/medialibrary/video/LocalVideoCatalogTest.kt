package com.reivex.browser.medialibrary.video

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalVideoCatalogTest {
    @Test fun groupsSeasonEpisodeBySharedNormalizedTitle() {
        val first = LocalVideoCatalog.parse("My.Series.S01E02.1080p.mkv", "application/octet-stream",
            Uri.parse("content://downloads/1"), 10)
        val second = LocalVideoCatalog.parse("My Series S01E03.mkv", "video/x-matroska",
            Uri.parse("content://downloads/2"), 20)

        assertEquals("My Series", first?.groupTitle)
        assertEquals(first?.groupTitle, second?.groupTitle)
        assertEquals(1, first?.season)
        assertEquals(2.0, first?.episode)
        assertEquals(3.0, second?.episode)
        assertTrue(first?.isEpisode == true)
    }

    @Test fun episodeWithoutSeasonMarkerRemainsAnEpisodeAndPlainVideosStayStandalone() {
        val episode = LocalVideoCatalog.parse("Show Episode 7.mkv", null, Uri.parse("content://downloads/1"), null)
        val movie = LocalVideoCatalog.parse("My Movie.mp4", "video/mp4", Uri.parse("content://downloads/2"), 0)

        assertEquals(7.0, episode?.episode)
        assertTrue(episode?.isEpisode == true)
        assertNull(movie?.episode)
        assertFalse(movie?.isEpisode == true)
        assertNull(LocalVideoCatalog.parse("sample.pdf", "application/pdf", Uri.parse("content://downloads/3"), 10))
    }

    @Test fun onlyAppProvidedContentUrisAreAccepted() {
        assertTrue(LocalVideoCatalog.isLocalReadableUri(Uri.parse("content://downloads/1")))
        assertFalse(LocalVideoCatalog.isLocalReadableUri(Uri.parse("file:///tmp/video.mp4")))
        assertFalse(LocalVideoCatalog.isLocalReadableUri(Uri.parse("https://example.invalid/video.mp4")))
    }

    @Test fun episodesPlayInOrderWithoutRepeatingAlternateFiles() {
        fun episode(file: String, index: Int) = requireNotNull(
            LocalVideoCatalog.parse(file, "video/mp4", Uri.parse("content://downloads/$index"), 42)
        )
        val a = episode("My Series S01E01.mp4", 1)
        val b = episode("My Series S01E02.mp4", 2)
        val alternate = episode("My Series S01E02.mkv", 3)
        val c = episode("My Series S02E01.mp4", 4)
        assertEquals(listOf(a, alternate, c), episodePlaybackQueue(alternate, listOf(c, b, a)))
    }

    @Test fun sendsLookupTitlesWithoutPathsOrReleaseYearSuffixes() {
        assertEquals("Um filme", onlineLookupTitle("Um filme (2008)", 2008))
        assertEquals("Um filme", onlineLookupTitle("Um filme [2008]", 2008))
        assertNull(onlineLookupTitle("file:///sdcard/Um filme (2008).mp4", 2008))
        assertNull(onlineLookupTitle("privado/Um filme", null))
        assertNull(onlineLookupTitle("Arquivo não identificado", null))
        val movie = LocalVideoCatalog.parse("Um filme (2008).mp4", "video/mp4", Uri.parse("content://downloads/2"), 0)
        assertEquals(2008, movie?.releaseYear)
    }

    @Test fun clampsResumePositionToKnownPlayableRange() {
        assertEquals(0L, resumePositionFor(-1, 100))
        assertEquals(0L, resumePositionFor(50, 0))
        assertEquals(99L, resumePositionFor(500, 100))
        assertEquals(10L, resumePositionFor(10, 100))
    }
}
