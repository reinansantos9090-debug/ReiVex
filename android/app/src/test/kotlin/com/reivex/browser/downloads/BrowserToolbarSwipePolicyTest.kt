package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserToolbarSwipePolicyTest {
    private val order = listOf("tab-a", "tab-b", "tab-c")

    private fun context(
        active: String = "tab-b",
        enabled: Boolean = true,
        normal: Boolean = true,
        captured: List<String> = order,
        current: List<String> = order,
        dragging: Boolean = false,
        modal: Boolean = false,
        fullscreen: Boolean = false,
        editable: Boolean = false,
    ) = BrowserToolbarSwipePolicy.Context(enabled, normal, captured, current, active,
        activeDrag = dragging, modalOpen = modal, fullscreen = fullscreen, editableFieldFocused = editable)

    @Test fun deliberateHorizontalSwipeSelectsExactlyOneVisualNeighbor() {
        val next = BrowserToolbarSwipePolicy.destination(context(), dx = -100f, dy = 20f)
        assertTrue(next.shouldSwitch)
        assertEquals("tab-c", next.targetTabId)
        assertEquals("tab-a", BrowserToolbarSwipePolicy.destination(context(), dx = 100f, dy = 0f).targetTabId)
    }

    @Test fun neverWrapsAtEnds() {
        assertEquals(BrowserToolbarSwipePolicy.Rejection.NO_ADJACENT_TAB,
            BrowserToolbarSwipePolicy.destination(context(active = "tab-a"), 100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.NO_ADJACENT_TAB,
            BrowserToolbarSwipePolicy.destination(context(active = "tab-c"), -100f, 0f).rejection)
    }

    @Test fun requiresEnabledNormalProfileAndFreshOrderSnapshot() {
        assertEquals(BrowserToolbarSwipePolicy.Rejection.DISABLED,
            BrowserToolbarSwipePolicy.destination(context(enabled = false), -100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.PRIVATE_PROFILE,
            BrowserToolbarSwipePolicy.destination(context(normal = false), -100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.STALE_SNAPSHOT,
            BrowserToolbarSwipePolicy.destination(context(current = listOf("tab-c", "tab-b", "tab-a")), -100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.ACTIVE_TAB_MISSING,
            BrowserToolbarSwipePolicy.destination(context(active = "deleted"), -100f, 0f).rejection)
    }

    @Test fun tapsVerticalAndWeakDiagonalGesturesAreIgnored() {
        assertFalse(BrowserToolbarSwipePolicy.destination(context(), 20f, 1f).shouldSwitch)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.NOT_INTENTIONAL,
            BrowserToolbarSwipePolicy.destination(context(), 100f, 90f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.NOT_INTENTIONAL,
            BrowserToolbarSwipePolicy.destination(context(), 40f, 0f).rejection)
    }

    @Test fun dragModalFullscreenAndEditableFieldBlockSwitch() {
        listOf(
            context(dragging = true), context(modal = true), context(fullscreen = true), context(editable = true),
        ).forEach { state ->
            assertEquals(BrowserToolbarSwipePolicy.Rejection.BLOCKED_UI_STATE,
                BrowserToolbarSwipePolicy.destination(state, -100f, 0f).rejection)
        }
    }

    @Test fun malformedTabOrdersAndNonFiniteMotionAreRejected() {
        assertEquals(BrowserToolbarSwipePolicy.Rejection.INVALID_TABS,
            BrowserToolbarSwipePolicy.destination(context(captured = listOf("a", "a"), current = listOf("a", "a")), -100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.INVALID_TABS,
            BrowserToolbarSwipePolicy.destination(context(captured = listOf(" "), current = listOf(" "), active = " "), -100f, 0f).rejection)
        assertEquals(BrowserToolbarSwipePolicy.Rejection.NOT_INTENTIONAL,
            BrowserToolbarSwipePolicy.destination(context(), Float.NaN, 0f).rejection)
    }
}
