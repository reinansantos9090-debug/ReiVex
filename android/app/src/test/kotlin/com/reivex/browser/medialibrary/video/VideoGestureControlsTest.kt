package com.reivex.browser.medialibrary.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.dp
import com.reivex.browser.medialibrary.video.player.VideoPlayerOverlayHeights
import com.reivex.browser.medialibrary.video.player.videoPlayerOverlayHeights

class VideoGestureControlsTest {
    @Test
    fun directionRequiresTouchSlopAndClearDominanceLikeTheHistoricalPlayer() {
        assertEquals(VideoGesturePolicy.Direction.NONE, VideoGesturePolicy.direction(5f, 7f, 12f))
        assertEquals(VideoGesturePolicy.Direction.NONE, VideoGesturePolicy.direction(100f, 90f, 12f))
        assertEquals(VideoGesturePolicy.Direction.HORIZONTAL, VideoGesturePolicy.direction(180f, 12f, 12f))
        assertEquals(VideoGesturePolicy.Direction.VERTICAL, VideoGesturePolicy.direction(12f, 180f, 12f))
    }

    @Test
    fun sideZonesLeaveTheMiddleFortyPercentNeutral() {
        assertEquals(VideoGesturePolicy.Side.LEFT, VideoGesturePolicy.side(399f, 1_000))
        assertEquals(VideoGesturePolicy.Side.CENTER, VideoGesturePolicy.side(400f, 1_000))
        assertEquals(VideoGesturePolicy.Side.CENTER, VideoGesturePolicy.side(600f, 1_000))
        assertEquals(VideoGesturePolicy.Side.RIGHT, VideoGesturePolicy.side(601f, 1_000))
        assertEquals(VideoGesturePolicy.Side.CENTER, VideoGesturePolicy.side(1f, 0))
    }

    @Test
    fun verticalDeltasMatchOriginalScaleAndDirection() {
        assertEquals(0.06f, VideoGesturePolicy.verticalDeltaFraction(-100f, 1_000), 0.0001f)
        assertEquals(-0.06f, VideoGesturePolicy.verticalDeltaFraction(100f, 1_000), 0.0001f)
        assertEquals(0.12f, VideoGesturePolicy.verticalDeltaFraction(-1_000f, 1_000), 0.0001f)
        assertEquals(0f, VideoGesturePolicy.verticalDeltaFraction(Float.NaN, 1_000), 0.0001f)
        assertEquals(0f, VideoGesturePolicy.verticalDeltaFraction(-10f, 0), 0.0001f)
    }

    @Test
    fun horizontalSeekingScalesToTwoMinutesPerViewportAndClampsToMedia() {
        assertEquals(160_000L, VideoGesturePolicy.horizontalSeekTarget(100_000L, 500f, 1_000f, 500_000L))
        assertEquals(0L, VideoGesturePolicy.horizontalSeekTarget(5_000L, -1_000f, 1_000f, 500_000L))
        assertEquals(500_000L, VideoGesturePolicy.horizontalSeekTarget(490_000L, 1_000f, 1_000f, 500_000L))
        assertEquals(10_000L, VideoGesturePolicy.horizontalSeekTarget(10_000L, 100f, 0f, 100_000L))
    }

    @Test
    fun doubleTapSkipsTheCenterAndClampsBothEnds() {
        assertNull(VideoGesturePolicy.doubleTapSeekTarget(10_000L, 100_000L, 10, VideoGesturePolicy.Side.CENTER))
        assertEquals(0L, VideoGesturePolicy.doubleTapSeekTarget(3_000L, 100_000L, 10, VideoGesturePolicy.Side.LEFT))
        assertEquals(20_000L, VideoGesturePolicy.doubleTapSeekTarget(10_000L, 100_000L, 10, VideoGesturePolicy.Side.RIGHT))
        assertEquals(100_000L, VideoGesturePolicy.doubleTapSeekTarget(99_000L, 100_000L, 10, VideoGesturePolicy.Side.RIGHT))
        assertNull(VideoGesturePolicy.doubleTapSeekTarget(10_000L, 0L, 10, VideoGesturePolicy.Side.RIGHT))
    }

    @Test
    fun pinchZoomAndPanStayWithinTheVideoSurfaceBounds() {
        assertEquals(1f, VideoGesturePolicy.clampZoom(0.5f, 1f, 3f), 0.0001f)
        assertEquals(2.5f, VideoGesturePolicy.clampZoom(2.5f, 1f, 3f), 0.0001f)
        assertEquals(3f, VideoGesturePolicy.clampZoom(4f, 1f, 3f), 0.0001f)
        val bounds = VideoGesturePolicy.panBounds(surfaceWidth = 1_000f, surfaceHeight = 600f, scale = 2f)
        assertEquals(500f, bounds.maxX, 0.0001f)
        assertEquals(300f, bounds.maxY, 0.0001f)
        assertEquals(Pair(500f, -300f), VideoGesturePolicy.clampTranslation(900f, -800f, bounds))
        assertEquals(VideoGesturePolicy.PanBounds(0f, 0f), VideoGesturePolicy.panBounds(1_000f, 600f, 1f))
    }

    @Test
    fun secondPointerCancelsSingleFingerGestureWithoutDisarmingAnAllowedPinch() {
        assertTrue(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = true,
            locked = false,
            inPictureInPicture = false,
            startAllowed = true,
            ignoreUntilUp = false,
        ))
        assertFalse(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = true, locked = true, inPictureInPicture = false, startAllowed = true, ignoreUntilUp = false,
        ))
        assertFalse(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = true, locked = false, inPictureInPicture = true, startAllowed = true, ignoreUntilUp = false,
        ))
        assertFalse(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = true, locked = false, inPictureInPicture = false, startAllowed = false, ignoreUntilUp = false,
        ))
        assertFalse(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = true, locked = false, inPictureInPicture = false, startAllowed = true, ignoreUntilUp = true,
        ))
        assertFalse(VideoGesturePolicy.canBeginPinch(
            pinchZoomEnabled = false, locked = false, inPictureInPicture = false, startAllowed = true, ignoreUntilUp = false,
        ))
    }

    @Test
    fun longPressSessionRestoresThePreHoldRateOnReleaseOrCancellation() {
        val session = TemporaryPlaybackSpeed()
        assertEquals(1.25f, session.begin(currentSpeed = 1.25f, requestedSpeed = 2f)!!, 0.0001f)
        // Re-entry must not overwrite the speed to be restored.
        assertEquals(1.25f, session.begin(currentSpeed = 2f, requestedSpeed = 1.75f)!!, 0.0001f)
        assertEquals(1.25f, session.finish()!!, 0.0001f)
        assertNull(session.finish())

        assertEquals(1f, session.begin(currentSpeed = Float.NaN, requestedSpeed = 2f)!!, 0.0001f)
        // `finish` is the same restoration operation on ACTION_UP and ACTION_CANCEL.
        assertEquals(1f, session.finish()!!, 0.0001f)
    }

    @Test
    fun overlayTouchRegionsMatchTheHistoricalPortraitAndLandscapeBounds() {
        assertEquals(
            VideoPlayerOverlayHeights(132.dp, 110.dp, 172.dp),
            videoPlayerOverlayHeights(landscape = false),
        )
        assertEquals(
            VideoPlayerOverlayHeights(108.dp, 100.dp, 136.dp),
            videoPlayerOverlayHeights(landscape = true),
        )
    }

    @Test
    fun gestureStreamCaptureExcludesPipControlsAndSystemEdges() {
        assertTrue(VideoGesturePolicy.shouldCaptureTouchStream(
            inPictureInPicture = false,
            touchesControl = false,
            systemGestureEdge = false,
        ))
        assertFalse(VideoGesturePolicy.shouldCaptureTouchStream(
            inPictureInPicture = true,
            touchesControl = false,
            systemGestureEdge = false,
        ))
        assertFalse(VideoGesturePolicy.shouldCaptureTouchStream(
            inPictureInPicture = false,
            touchesControl = true,
            systemGestureEdge = false,
        ))
        assertFalse(VideoGesturePolicy.shouldCaptureTouchStream(
            inPictureInPicture = false,
            touchesControl = false,
            systemGestureEdge = true,
        ))
    }

    @Test
    fun ordinaryPlayerBindingUpdatesKeepTheTemporarySpeedSessionActive() {
        val player = Any()
        val replacementPlayer = Any()
        assertFalse(isPlayerBindingChanged(player, player))
        assertTrue(isPlayerBindingChanged(player, replacementPlayer))
        val session = TemporaryPlaybackSpeed()
        assertEquals(1.25f, session.begin(currentSpeed = 1.25f, requestedSpeed = 2f)!!, 0.0001f)
        assertEquals(1.25f, session.begin(currentSpeed = 2f, requestedSpeed = 1.75f)!!, 0.0001f)
        assertEquals(1.25f, session.finish()!!, 0.0001f)
    }

    @Test
    fun optionsBackClosesThePanelBeforeExitingAndDoesNotConsumePipBack() {
        assertTrue(shouldCloseVideoOptionsPanelOnBack(panelVisible = true, inPictureInPicture = false))
        assertFalse(shouldCloseVideoOptionsPanelOnBack(panelVisible = false, inPictureInPicture = false))
        assertFalse(shouldCloseVideoOptionsPanelOnBack(panelVisible = true, inPictureInPicture = true))
    }

    @Test
    fun unsupportedTemporaryRatesFailClosedToNormalSpeed() {
        assertEquals(1f, VideoGesturePolicy.normalizeSpeed(Float.NaN), 0.0001f)
        assertEquals(1f, VideoGesturePolicy.normalizeSpeed(3f), 0.0001f)
        assertEquals(1.75f, VideoGesturePolicy.normalizeSpeed(1.75f), 0.0001f)
        assertFalse(VideoGesturePolicy.normalizeSpeed(0f) > 0f && VideoGesturePolicy.normalizeSpeed(0f) != 1f)
    }
}
