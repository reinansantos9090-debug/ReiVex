package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageJumpPolicyTest {
    private val request = BrowserPageJumpPolicy.Request("tab-1", "https://example.test/page", 7)

    private fun context(
        profile: Boolean = true,
        activeTab: String = "tab-1",
        url: String = request.pageUrl,
        epoch: Int = 7,
        live: Boolean = true,
        home: Boolean = false,
        fullscreen: Boolean = false,
        loading: Boolean = false,
        y: Int = 40,
        max: Int = 200,
    ) = BrowserPageJumpPolicy.Context(activeTab, profile, url, epoch, live, home, fullscreen, loading, y, max)

    @Test fun explicitTopAndBottomCommandsReturnOnlyLiveWebViewTargets() {
        assertEquals(0, BrowserPageJumpPolicy.decide(request, context(y = 50), BrowserPageJumpPolicy.Destination.TOP).targetY)
        assertEquals(200, BrowserPageJumpPolicy.decide(request, context(y = 50), BrowserPageJumpPolicy.Destination.BOTTOM).targetY)
    }

    @Test fun refusesPrivateInactiveStaleAndMissingWebViewContexts() {
        assertEquals(BrowserPageJumpPolicy.Rejection.PRIVATE_PROFILE,
            BrowserPageJumpPolicy.decide(request, context(profile = false), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.INACTIVE_TAB,
            BrowserPageJumpPolicy.decide(request, context(activeTab = "tab-2"), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.STALE_PAGE,
            BrowserPageJumpPolicy.decide(request, context(epoch = 8), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.STALE_PAGE,
            BrowserPageJumpPolicy.decide(request, context(url = "https://example.test/other"), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.NO_LIVE_WEBVIEW,
            BrowserPageJumpPolicy.decide(request, context(live = false), BrowserPageJumpPolicy.Destination.TOP).rejection)
    }

    @Test fun homeBlankLoadingAndFullscreenPagesAreRejected() {
        assertEquals(BrowserPageJumpPolicy.Rejection.HOME_OR_BLANK,
            BrowserPageJumpPolicy.decide(request, context(home = true), BrowserPageJumpPolicy.Destination.BOTTOM).rejection)
        val blankRequest = BrowserPageJumpPolicy.Request("tab-1", "about:blank", 7)
        assertEquals(BrowserPageJumpPolicy.Rejection.HOME_OR_BLANK,
            BrowserPageJumpPolicy.decide(blankRequest, context(url = "about:blank"), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.FULLSCREEN,
            BrowserPageJumpPolicy.decide(request, context(fullscreen = true), BrowserPageJumpPolicy.Destination.TOP).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.PAGE_LOADING,
            BrowserPageJumpPolicy.decide(request, context(loading = true), BrowserPageJumpPolicy.Destination.TOP).rejection)
    }

    @Test fun noOpsAtDestinationAndInvalidScrollRangesAreRejected() {
        assertFalse(BrowserPageJumpPolicy.decide(request, context(y = 0), BrowserPageJumpPolicy.Destination.TOP).allowed)
        assertEquals(BrowserPageJumpPolicy.Rejection.ALREADY_AT_DESTINATION,
            BrowserPageJumpPolicy.decide(request, context(y = 200, max = 200), BrowserPageJumpPolicy.Destination.BOTTOM).rejection)
        assertEquals(BrowserPageJumpPolicy.Rejection.INVALID_SCROLL,
            BrowserPageJumpPolicy.decide(request, context(y = 250, max = 200), BrowserPageJumpPolicy.Destination.BOTTOM).rejection)
    }
}
