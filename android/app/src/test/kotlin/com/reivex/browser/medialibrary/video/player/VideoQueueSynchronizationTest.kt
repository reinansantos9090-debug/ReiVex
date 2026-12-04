package com.reivex.browser.medialibrary.video.player

import org.junit.Assert.assertEquals
import org.junit.Test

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
}
