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
    @Test fun restoresDesktopChoicesWithoutReopeningSensitiveAddresses() {
        val restored = restoreNormalBrowserTabs(listOf("https://example.com/file?token=secret",
            "https://example.com/docs", "https://example.com/account#private"), "110")
        assertEquals(listOf("", "https://example.com/docs", ""), restored.map { it.address })
        assertEquals(listOf(true,true,false), restored.map { it.desktop })
        assertEquals("110", encodeDesktopFlags(restored))
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), null).single().desktop)
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), "11").single().desktop)
        assertFalse(restoreNormalBrowserTabs(listOf("https://example.com"), "x").single().desktop)
    }

    @Test fun onlySupportedPageTextScalesAreAccepted() {
        assertEquals(100, browserTextScale(null))
        assertEquals(100, browserTextScale("1000"))
        assertEquals(100, browserTextScale("invalid"))
        assertEquals(115, browserTextScale("115"))
        assertEquals(150, browserTextScale("150"))
    }
}
