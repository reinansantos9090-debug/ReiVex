package com.reivex.browser.medialibrary.video.player

import android.net.Uri
import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoQueueSynchronizationTest {
    @Test
    fun republishedProgressiveMediaKeepsTheExistingPlayerItem() {
        assertEquals(
            VideoQueueUpdate.KEEP,
            videoQueueUpdate(listOf("content://media/video/1"), listOf("content://media/video/1")),
        )
    }

    @Test
    fun newlyPublishedQueueItemsCanBeAddedWithoutRepreparingCurrentMedia() {
        assertEquals(
            VideoQueueUpdate.ADD,
            videoQueueUpdate(
                listOf("content://media/video/1"),
                listOf("content://media/video/1", "content://media/video/2"),
            ),
        )
    }

    @Test
    fun newlyPublishedItemsCanBeInsertedWithoutRepreparingCurrentMedia() {
        assertEquals(
            VideoQueueUpdate.ADD,
            videoQueueUpdate(
                listOf("content://media/video/1", "content://media/video/3"),
                listOf("content://media/video/1", "content://media/video/2", "content://media/video/3"),
            ),
        )
    }

    @Test
    fun queueReordersAndRemovalsRequireReplacement() {
        assertEquals(
            VideoQueueUpdate.REPLACE,
            videoQueueUpdate(
                listOf("content://media/video/2", "content://media/video/1"),
                listOf("content://media/video/1", "content://media/video/2"),
            ),
        )
        assertEquals(
            VideoQueueUpdate.REPLACE,
            videoQueueUpdate(listOf("content://media/video/1", "content://media/video/2"), listOf("content://media/video/1")),
        )
    }
    @Test
    fun keepsItemsWhenSubtitleConfigurationsAreUnchanged() {
        val media = item("content://library/video.mkv")

        assertEquals(emptyList<Int>(), subtitleConfigurationUpdateIndices(listOf(media), listOf(media)))
    }

    @Test
    fun detectsLateSubtitleConfigurationForTheSameVideoUri() {
        val videoUri = "content://library/video.mkv"
        val existing = item(videoUri)
        val requested = item(videoUri, listOf(subtitle("content://library/video.srt")))

        assertEquals(listOf(0), subtitleConfigurationUpdateIndices(listOf(existing), listOf(requested)))
    }

    @Test
    fun doesNotTreatADifferentVideoUriAsASubtitleOnlyUpdate() {
        val existing = item("content://library/old.mkv")
        val requested = item("content://library/new.mkv", listOf(subtitle("content://library/new.srt")))

        assertEquals(emptyList<Int>(), subtitleConfigurationUpdateIndices(listOf(existing), listOf(requested)))
    }

    private fun item(uri: String, subtitles: List<MediaItem.SubtitleConfiguration> = emptyList()) =
        MediaItem.Builder().setUri(uri).setSubtitleConfigurations(subtitles).build()

    private fun subtitle(uri: String) = MediaItem.SubtitleConfiguration.Builder(Uri.parse(uri))
        .setMimeType("application/x-subrip")
        .setLanguage("pt")
        .build()
}
