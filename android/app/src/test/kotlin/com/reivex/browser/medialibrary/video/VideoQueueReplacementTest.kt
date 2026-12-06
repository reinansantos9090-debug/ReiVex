package com.reivex.browser.medialibrary.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoQueueReplacementTest {
    @Test
    fun addingAnEpisodeBeforeThePlayingOneKeepsItsUriExactPositionAndPauseState() {
        val replacement = resolveVideoQueueReplacement(
            snapshot = VideoPlaybackSnapshot(
                mediaUri = "content://library/episode-3.mkv",
                positionMs = 42_137L,
                playWhenReady = false,
            ),
            selectedUri = "content://library/episode-1.mkv",
            queueUris = listOf(
                "content://library/episode-1.mkv",
                "content://library/episode-2.mkv",
                "content://library/episode-3.mkv",
            ),
            selectionChanged = false,
            initial = false,
            initialPositionMs = 0L,
        )

        assertEquals(VideoQueueReplacement(mediaItemIndex = 2, positionMs = 42_137L, playWhenReady = false), replacement)
    }

    @Test
    fun subtitleRefreshKeepsTheCurrentlyPlayingEpisodeAndPosition() {
        val replacement = resolveVideoQueueReplacement(
            snapshot = VideoPlaybackSnapshot("content://library/episode-2.mkv", 18_501L, playWhenReady = true),
            selectedUri = "content://library/episode-1.mkv",
            queueUris = listOf("content://library/episode-1.mkv", "content://library/episode-2.mkv"),
            selectionChanged = false,
            initial = false,
            initialPositionMs = 0L,
        )

        assertEquals(VideoQueueReplacement(mediaItemIndex = 1, positionMs = 18_501L, playWhenReady = true), replacement)
    }

    @Test
    fun explicitSelectionUsesThatItemAndItsSavedPosition() {
        val replacement = resolveVideoQueueReplacement(
            snapshot = VideoPlaybackSnapshot("content://library/episode-3.mkv", 42_137L, playWhenReady = false),
            selectedUri = "content://library/episode-2.mkv",
            queueUris = listOf("content://library/episode-1.mkv", "content://library/episode-2.mkv", "content://library/episode-3.mkv"),
            selectionChanged = true,
            initial = false,
            initialPositionMs = 9_876L,
        )

        assertEquals(VideoQueueReplacement(mediaItemIndex = 1, positionMs = 9_876L, playWhenReady = true), replacement)
    }

    @Test
    fun removedCurrentItemDoesNotFallBackToTheFirstEpisode() {
        val replacement = resolveVideoQueueReplacement(
            snapshot = VideoPlaybackSnapshot("content://library/episode-3.mkv", 42_137L, playWhenReady = false),
            selectedUri = "content://library/episode-1.mkv",
            queueUris = listOf("content://library/episode-1.mkv", "content://library/episode-2.mkv"),
            selectionChanged = false,
            initial = false,
            initialPositionMs = 0L,
        )

        assertNull(replacement)
    }
}
