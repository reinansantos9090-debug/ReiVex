package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserLocationPolicyTest {
    @Test fun requiresVisibleCommittedHttpsTopOrigin() {
        assertEquals("https://example.com", BrowserLocationPolicy.trustedOrigin(
            "https://EXAMPLE.com:443/", "https://example.com", "https://example.com/page", true,
        ))
        assertNull(BrowserLocationPolicy.trustedOrigin(
            "https://third.example/", "https://example.com", "https://example.com/page", true,
        ))
        assertNull(BrowserLocationPolicy.trustedOrigin(
            "https://example.com", "https://example.com", "https://example.com/page", false,
        ))
        assertNull(BrowserLocationPolicy.trustedOrigin(
            "http://example.com", "http://example.com", "http://example.com/page", true,
        ))
    }

    @Test fun callbackOriginIsAnOriginNotAPageOrAlternatePort() {
        listOf("https://example.com/other", "https://example.com?x=y", "https://example.com:8443", "https://user@example.com").forEach {
            assertNull(BrowserLocationPolicy.trustedOrigin(
                it, "https://example.com", "https://example.com/page", true,
            ))
        }
    }

    @Test fun grantsCannotCrossNavigationOrOutliveVisibility() {
        assertTrue(BrowserLocationPolicy.canGrant("https://example.com", 5, "https://example.com", 5, true))
        assertFalse(BrowserLocationPolicy.canGrant("https://example.com", 5, "https://example.com", 6, true))
        assertFalse(BrowserLocationPolicy.canGrant("https://example.com", 5, "https://another.example", 5, true))
        assertFalse(BrowserLocationPolicy.canGrant("https://example.com", 5, "https://example.com", 5, false))
    }
}
