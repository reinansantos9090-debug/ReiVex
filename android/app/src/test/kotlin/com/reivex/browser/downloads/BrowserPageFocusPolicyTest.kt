package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageFocusPolicyTest {
    private fun eligible(url: String = "https://example.test") = BrowserPageFocusPolicy.canEnter(
        privateMode = false, profileAvailable = true, tabIsActive = true, pageCommitted = true,
        pageUrl = url, loading = false, failed = false, videoFullscreen = false,
    )

    @Test fun enterRequiresAnActiveCommittedNormalWebPage() {
        assertTrue(eligible())
        assertFalse(eligible("http://example.test"))
        assertFalse(eligible("file:///local"))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, true, true, false,
            "https://example.test", false, false, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(true, true, true, true,
            "https://example.test", false, false, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, true, true, true,
            "https://example.test", true, false, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, true, true, true,
            "https://example.test", false, true, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, false, true, true,
            "https://example.test", false, false, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, true, false, true,
            "https://example.test", false, false, false))
        assertFalse(BrowserPageFocusPolicy.canEnter(false, true, true, true,
            "https://example.test", false, false, true))
    }

    @Test fun exitConditionsCoverPrivacyNavigationErrorsAndVideoFullscreen() {
        assertFalse(BrowserPageFocusPolicy.shouldExit(false, false, false, false, false))
        assertTrue(BrowserPageFocusPolicy.shouldExit(true, false, false, false, false))
        assertTrue(BrowserPageFocusPolicy.shouldExit(false, true, false, false, false))
        assertTrue(BrowserPageFocusPolicy.shouldExit(false, false, true, false, false))
        assertTrue(BrowserPageFocusPolicy.shouldExit(false, false, false, true, false))
        assertTrue(BrowserPageFocusPolicy.shouldExit(false, false, false, false, true))
    }
}
