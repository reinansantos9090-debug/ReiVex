package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserAutoScrollTest {
    @Test fun rejectsOutOfRangeSpeedAndInvalidDensity() {
        val controller = BrowserAutoScroll()
        assertFalse(controller.start(BrowserAutoScroll.MIN_SPEED_DP_PER_SECOND - 1, 1f, context()))
        assertEquals(BrowserAutoScroll.StopReason.INVALID_SPEED, controller.lastStopReason)
        assertFalse(controller.start(BrowserAutoScroll.MAX_SPEED_DP_PER_SECOND + 1, 1f, context()))
        assertEquals(BrowserAutoScroll.StopReason.INVALID_SPEED, controller.lastStopReason)
        assertFalse(controller.start(80, Float.NaN, context()))
        assertEquals(BrowserAutoScroll.StopReason.INVALID_DENSITY, controller.lastStopReason)
        assertFalse(controller.start(80, 9f, context()))
    }

    @Test fun startRequiresVisibleResumedNormalDefaultProfilePageWithScrollRoom() {
        assertFalse(BrowserAutoScroll().start(60, 1f, context(visible = false)))
        assertFalse(BrowserAutoScroll().start(60, 1f, context(resumed = false)))
        assertFalse(BrowserAutoScroll().start(60, 1f, context(privateMode = true)))
        assertFalse(BrowserAutoScroll().start(60, 1f, context(fullscreen = true)))
        val namedProfile = BrowserAutoScroll().start(60, 1f, context(profileId = "work"))
        assertFalse(namedProfile)

        val atEnd = BrowserAutoScroll()
        assertFalse(atEnd.start(60, 1f, context(scrollY = 100, maxScrollY = 100)))
        assertEquals(BrowserAutoScroll.StopReason.END_OF_PAGE, atEnd.lastStopReason)
    }

    @Test fun speedDensityAndFrameTimeProduceSensibleBoundedPixels() {
        val slow = BrowserAutoScroll()
        assertTrue(slow.start(60, 2f, context()))
        assertEquals(12, slow.advanceFrame(100, context()))
        assertEquals(12, slow.advanceFrame(1000, context())) // Long stalls are capped to 100 ms.

        val fast = BrowserAutoScroll()
        assertTrue(fast.start(240, 4f, context()))
        assertEquals(96, fast.advanceFrame(100, context()))
        assertEquals(BrowserAutoScroll.MAX_FRAME_DELTA_MS, 100L)
    }

    @Test fun fractionalFramesAccumulateWithoutLosingSlowSpeedProgress() {
        val controller = BrowserAutoScroll()
        assertTrue(controller.start(BrowserAutoScroll.MIN_SPEED_DP_PER_SECOND, 1f, context()))
        repeat(3) { assertEquals(0, controller.advanceFrame(25, context())) }
        assertEquals(1, controller.advanceFrame(25, context()))
    }

    @Test fun stopsAtEndAndNeverReturnsNegativeOrFurtherMovement() {
        val controller = BrowserAutoScroll()
        assertTrue(controller.start(120, 1f, context(scrollY = 95, maxScrollY = 100)))
        assertEquals(5, controller.advanceFrame(100, context(scrollY = 95, maxScrollY = 100)))
        assertEquals(BrowserAutoScroll.State.STOPPED, controller.state)
        assertEquals(BrowserAutoScroll.StopReason.END_OF_PAGE, controller.lastStopReason)
        assertEquals(0, controller.advanceFrame(100, context(scrollY = 100, maxScrollY = 100)))

        val alreadyAtEnd = BrowserAutoScroll()
        assertTrue(alreadyAtEnd.start(120, 1f, context()))
        assertEquals(0, alreadyAtEnd.advanceFrame(100, context(scrollY = 100, maxScrollY = 100)))
        assertEquals(BrowserAutoScroll.StopReason.END_OF_PAGE, alreadyAtEnd.lastStopReason)
    }

    @Test fun staleTabProfileNavigationOrInvalidVisibilityStopsWithZeroMovement() {
        assertStopsFor(BrowserAutoScroll.StopReason.TAB_CHANGED, context(tabId = "tab-b"))
        assertStopsFor(BrowserAutoScroll.StopReason.PROFILE_CHANGED, context(profileId = "work"))
        assertStopsFor(BrowserAutoScroll.StopReason.DOCUMENT_NAVIGATION, context(navigationEpoch = 8))
        assertStopsFor(BrowserAutoScroll.StopReason.NOT_VISIBLE, context(visible = false))
        assertStopsFor(BrowserAutoScroll.StopReason.LIFECYCLE_PAUSED, context(resumed = false))
        assertStopsFor(BrowserAutoScroll.StopReason.PRIVATE_MODE, context(privateMode = true))
        assertStopsFor(BrowserAutoScroll.StopReason.FULLSCREEN, context(fullscreen = true))
    }

    @Test fun touchStopPauseResumeAndDisposeDoNotLeaveAFrameRunning() {
        val touch = BrowserAutoScroll()
        assertTrue(touch.start(60, 1f, context()))
        touch.stop(BrowserAutoScroll.StopReason.USER_TOUCH)
        assertEquals(0, touch.advanceFrame(100, context()))
        assertEquals(BrowserAutoScroll.StopReason.USER_TOUCH, touch.lastStopReason)

        val paused = BrowserAutoScroll()
        assertTrue(paused.start(60, 1f, context()))
        assertTrue(paused.pause())
        assertEquals(BrowserAutoScroll.State.PAUSED, paused.state)
        assertEquals(0, paused.advanceFrame(100, context()))
        assertTrue(paused.resume(context()))
        assertFalse(paused.resume(context()))
        paused.stop(BrowserAutoScroll.StopReason.DISPOSED)
        assertEquals(BrowserAutoScroll.State.STOPPED, paused.state)
        assertEquals(0, paused.advanceFrame(100, context()))
    }

    @Test fun lifecycleCannotResumeAfterThePageStampChanges() {
        val controller = BrowserAutoScroll()
        assertTrue(controller.start(60, 1f, context()))
        assertTrue(controller.pause())
        assertFalse(controller.resume(context(navigationEpoch = 8)))
        assertEquals(BrowserAutoScroll.State.STOPPED, controller.state)
        assertEquals(BrowserAutoScroll.StopReason.DOCUMENT_NAVIGATION, controller.lastStopReason)
    }

    private fun assertStopsFor(reason: BrowserAutoScroll.StopReason, changed: BrowserAutoScroll.Context) {
        val controller = BrowserAutoScroll()
        assertTrue(controller.start(60, 1f, context()))
        assertEquals(0, controller.advanceFrame(16, changed))
        assertEquals(BrowserAutoScroll.State.STOPPED, controller.state)
        assertEquals(reason, controller.lastStopReason)
    }

    private fun context(
        tabId: String = "tab-a",
        profileId: String = DEFAULT_BROWSER_PROFILE_ID,
        navigationEpoch: Long = 7,
        visible: Boolean = true,
        resumed: Boolean = true,
        privateMode: Boolean = false,
        fullscreen: Boolean = false,
        scrollY: Int = 0,
        maxScrollY: Int = 1_000,
    ) = BrowserAutoScroll.Context(
        tabId, profileId, navigationEpoch, visible, resumed, privateMode, fullscreen, scrollY, maxScrollY,
    )
}
