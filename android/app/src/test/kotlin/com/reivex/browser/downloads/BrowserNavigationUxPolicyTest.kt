package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserNavigationUxPolicyTest {
    @Test fun homeAcceptsOnlyExplicitValidatedHttps() {
        assertEquals("https://example.com/home", BrowserNavigationUxPolicy.homePage(" https://example.com/home "))
        listOf("example.com", "http://example.com", "https://user@example.com", "https://example.com/home?secret=x", "https://example.com/#secret", "hello world").forEach {
            assertNull(BrowserNavigationUxPolicy.homePage(it))
        }
    }

    @Test fun longPressRejectsAnythingOtherThanActualHttpUrls() {
        assertEquals("http://example.com/file", BrowserNavigationUxPolicy.linkTarget("http://example.com/file"))
        listOf("example.com", "javascript:alert(1)", "file:///docs/a", "intent://share", "https://user@example.com").forEach {
            assertNull(BrowserNavigationUxPolicy.linkTarget(it))
        }
    }

    @Test fun desktopModeUsesActualChromeVersionAndMobileCanBeRestored() {
        val mobile = "Mozilla/5.0 (Linux; Android 16; Device; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/141.0.0.0 Mobile Safari/537.36"
        assertFalse(BrowserNavigationUxPolicy.mobileUserAgent(mobile).contains("; wv"))
        val desktop = BrowserNavigationUxPolicy.desktopUserAgent(mobile)!!
        assertTrue(desktop.contains("Chrome/141.0.0.0"))
        assertFalse(desktop.contains("Mobile"))
        assertFalse(desktop.contains("Android"))
        assertNull(BrowserNavigationUxPolicy.desktopUserAgent("Unrecognized provider"))
    }
}
