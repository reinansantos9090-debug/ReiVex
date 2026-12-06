package com.reivex.browser.medialibrary.video

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerOptionsTest {
    @Test fun persistsPlaybackCapsLanguageAndPresentation() {
        val context = RuntimeEnvironment.getApplication()
        val defaults = VideoPlayerPreferences(context).read()
        assertTrue(defaults.autoplay)
        val requested = defaults.copy(
            autoplay = false, speed = 1.25f, seekSeconds = 30, controlsSeconds = 0,
            maxResolution = 720, maxFps = 30, maxAudioChannels = 2,
            preferredAudio = "ja", preferredText = "pt-BR", captions = VideoCaptionMode.ON,
            captionScale = 1.5f, captionPaddingPercent = 16, embeddedStyle = false,
            autoPip = true, mediaNotification = true, rotationMode = "landscape", keepScreenOn = false, immersiveMode = "landscape", lockOnOpen = true, pipEnabled = false,
        )
        VideoPlayerPreferences(context).write(requested)
        assertEquals(requested, VideoPlayerPreferences(context).read())
    }

    @Test fun historicalImmersiveModesDependOnActualOrientation() {
        val portrait = android.content.res.Configuration.ORIENTATION_PORTRAIT
        val landscape = android.content.res.Configuration.ORIENTATION_LANDSCAPE
        assertEquals(true, useVideoImmersiveMode("always", portrait))
        assertEquals(false, useVideoImmersiveMode("never", landscape))
        assertEquals(false, useVideoImmersiveMode("landscape", portrait))
        assertEquals(true, useVideoImmersiveMode("landscape", landscape))
        assertEquals(listOf(0, 5, 10, 15, 30), allowedControllerTimers)
    }

    @Test fun sleepTimerUsesMonotonicDeadlineAndFormattingHandlesHours() {
        assertEquals(10L, remainingVideoSleepMs(deadline = 1000, now = 990))
        assertEquals(0L, remainingVideoSleepMs(deadline = 1000, now = 1001))
        assertEquals("1:00:02", formatPlayerTime(3_602_000L))
    }

    @Test fun acceptsPlaybackMarkerTimesOnlyWithinTheSpecifiedFormat() {
        assertEquals(62_000L, parseVideoMarkerTime("1:02"))
        assertEquals(3_602_000L, parseVideoMarkerTime("1:00:02"))
        assertEquals(null, parseVideoMarkerTime("1:99"))
        val marker = VideoMarkerRange(0, 7_000L)
        assertTrue(6_999L in marker)
        assertTrue(7_000L !in marker)
    }

    @Test fun privateMarkerStoreKeepsOnePositionPerVideo() {
        val context = RuntimeEnvironment.getApplication()
        val store = VideoBookmarkStore(context)
        val first = Uri.parse("content://local.test/videos/1")
        val second = Uri.parse("content://local.test/videos/2")
        store.save(first, listOf(VideoBookmark(2_000, "Início\n"), VideoBookmark(2_000, "Duplicata"),
            VideoBookmark(500, "Primeiro")))
        assertEquals(listOf(VideoBookmark(500, "Primeiro"), VideoBookmark(2_000, "Início")), store.read(first))
        assertTrue(store.read(second).isEmpty())
        store.saveRange(first, VideoMarkerKind.OPENING, VideoMarkerRange(0L, 7_000L))
        store.save(first, emptyList())
        assertTrue(store.read(first).isEmpty())
        assertEquals(VideoMarkerRange(0L, 7_000L), store.range(first, VideoMarkerKind.OPENING))
    }

    @Test fun activeQueueItemOwnsProgressClearAndInvalidActiveUriFallsBack() {
        val selected = Uri.parse("content://local.test/video/selected")
        val active = Uri.parse("content://local.test/video/active")
        val invalid = Uri.parse("https://example.test/video")

        assertEquals(active, videoProgressTargetUri(active, selected))
        assertEquals(selected, videoProgressTargetUri(invalid, selected))
        assertEquals(selected, videoProgressTargetUri(null, selected))
    }

    @Test fun trackSettingsActionAppearsOnlyWhenAtLeastOneTrackCanBeSelected() {
        assertTrue(com.reivex.browser.medialibrary.video.player.hasSelectablePlayerTracks(
            com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerUiState(audioTrackSelectionEnabled = true),
        ))
        assertTrue(com.reivex.browser.medialibrary.video.player.hasSelectablePlayerTracks(
            com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerUiState(subtitleTrackSelectionEnabled = true),
        ))
        assertEquals(false, com.reivex.browser.medialibrary.video.player.hasSelectablePlayerTracks(
            com.reivex.browser.medialibrary.video.player.ReiVexNativePlayerUiState(),
        ))
    }

    @Test fun progressiveReadWaitStopsForRemovedOrFailedItemsAndRetriesAfterProgress() {
        val terminal = setOf("ERROR", "CORRUPT", "CANCELLED")
        val ready = setOf("COMPLETE")
        assertEquals(
            ProgressiveReadRecovery.STOP,
            progressiveReadRecovery(false, "", 0L, 0L, ready, terminal),
        )
        assertEquals(
            ProgressiveReadRecovery.STOP,
            progressiveReadRecovery(true, "CANCELLED", 900L, 100L, ready, terminal),
        )
        assertEquals(
            ProgressiveReadRecovery.RETRY,
            progressiveReadRecovery(true, "DOWNLOADING", 101L, 100L, ready, terminal),
        )
        assertEquals(
            ProgressiveReadRecovery.RETRY,
            progressiveReadRecovery(true, "COMPLETE", 100L, 100L, ready, terminal),
        )
        assertEquals(
            ProgressiveReadRecovery.WAIT,
            progressiveReadRecovery(true, "DOWNLOADING", 100L, 100L, ready, terminal),
        )
    }

    @Test fun openingAShortVideoAtZeroDoesNotClearResumeProgress() {
        assertEquals(
            VideoProgressUpdate.Keep,
            videoProgressUpdate(durationMs = 3_000L, positionMs = 0L, playbackEnded = false),
        )
    }

    @Test fun completionClearsNearEndProgressButInterruptionKeepsIt() {
        assertEquals(
            VideoProgressUpdate.Save(2_950L),
            videoProgressUpdate(durationMs = 3_000L, positionMs = 2_950L, playbackEnded = false),
        )
        assertEquals(
            VideoProgressUpdate.Clear,
            videoProgressUpdate(durationMs = 3_000L, positionMs = 3_000L, playbackEnded = true),
        )
    }
}
