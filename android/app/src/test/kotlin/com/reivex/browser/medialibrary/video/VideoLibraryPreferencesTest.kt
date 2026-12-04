package com.reivex.browser.medialibrary.video

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoLibraryPreferencesTest {
    @Test fun libraryPreferencesPersistAndClampTheContinueWatchingLimit() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(VideoLibraryPreferences.PREFERENCES, 0).edit().clear().commit()
        val preferences = VideoLibraryPreferences(context)

        assertTrue(preferences.thumbnailsEnabled)
        assertEquals(VideoLibrarySortOrder.NAME, preferences.defaultSortOrder)
        assertEquals(VideoContinueWatchingPreferences(), preferences.continueWatching())

        preferences.thumbnailsEnabled = false
        preferences.defaultSortOrder = VideoLibrarySortOrder.RECENT
        preferences.setContinueWatching(VideoContinueWatchingPreferences(enabled = false, limit = 99))

        val reopened = VideoLibraryPreferences(context)
        assertFalse(reopened.thumbnailsEnabled)
        assertEquals(VideoLibrarySortOrder.RECENT, reopened.defaultSortOrder)
        assertEquals(VideoContinueWatchingPreferences(enabled = false, limit = VideoLibraryPreferences.MAX_CONTINUE_LIMIT),
            reopened.continueWatching())
    }

    @Test fun artworkIdentityChangesWhenMeasuredSourceMetadataChanges() {
        val uri = Uri.parse("CONTENT://media.example/video/5")
        val original = stableVideoArtworkIdentity(uri, 100L, 20L)

        assertEquals(original, stableVideoArtworkIdentity(Uri.parse("content://media.example/video/5"), 100L, 20L))
        assertTrue(original != stableVideoArtworkIdentity(uri, 101L, 20L))
        assertTrue(original != stableVideoArtworkIdentity(uri, 100L, 21L))
    }

    @Test fun resettingPlaybackAndGestureOptionsDoesNotRemoveResumePositions() {
        val context = RuntimeEnvironment.getApplication()
        val player = VideoPlayerPreferences(context)
        val uri = Uri.parse("content://media.example/video/reset-test")
        player.write(VideoPlaybackOptions(speed = 1.5f, autoplay = false))
        player.savePosition(uri, 42_000L)
        VideoGesturePreferences(context).write(PlayerGestureSettings(volumeEnabled = true))

        player.write(VideoPlaybackOptions())
        VideoGesturePreferences(context).write(PlayerGestureSettings())

        assertEquals(42_000L, player.position(uri))
        assertEquals(VideoPlaybackOptions(), player.read())
        assertEquals(PlayerGestureSettings(), VideoGesturePreferences(context).read())
    }

    @Test fun retiredCatalogCleanupDoesNotTouchLocalPlayerDataOrUnrelatedCache() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("reivex.media.migrations", 0).edit().clear().commit()
        val directories = listOf("verified-metadata-art", "catalog-metadata-art").map { name ->
            File(context.cacheDir, name).apply { mkdirs(); File(this, "old-cover").writeText("retired") }
        }
        val unrelated = File(context.cacheDir, "unrelated-cache-file").apply { writeText("keep") }
        val metadata = context.getSharedPreferences("reivex.media.metadata.v1", 0)
        metadata.edit().putString("cached-title", "retired").commit()
        val prefs = VideoPlayerPreferences(context)
        val video = Uri.parse("content://media.example/video/cleanup-test")
        prefs.savePosition(video, 12_000L)

        RetiredVideoMetadataCleanup.run(context)
        RetiredVideoMetadataCleanup.run(context)

        assertTrue(directories.none(File::exists))
        assertTrue(context.getSharedPreferences("reivex.media.metadata.v1", 0).all.isEmpty())
        assertTrue(unrelated.isFile)
        assertEquals(12_000L, prefs.position(video))
    }
}
