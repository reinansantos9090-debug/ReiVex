package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserDetectionRulesTest {
    @Test fun disabledEntriesMatchOnlyTheExactOrigin() {
        val rules = BrowserDetectionRules.change(emptySet(), "https://Example.org:443/videos?a=b", false)
        assertEquals(setOf("https://example.org"), rules)
        assertFalse(BrowserDetectionRules.enabled("https://example.org/video/other", rules))
        assertTrue(BrowserDetectionRules.enabled("https://www.example.org/video", rules))
        assertTrue(BrowserDetectionRules.enabled("https://example.org:8443/video", rules))
        assertTrue(BrowserDetectionRules.enabled("http://example.org/video", rules))
        assertFalse(BrowserDetectionRules.enabled(null, rules))
    }

    @Test fun persistsOnlyCanonicalHttpsOriginsWithoutUrlSecrets() {
        assertEquals(setOf("https://example.org", "https://example.org:8443"), BrowserDetectionRules.clean(setOf(
            "https://example.org", "https://example.org:8443", "https://example.org/path?token=value",
            "https://user:secret@example.org", "http://example.org", "file:///tmp/test", "https://EXAMPLE.org",
        )))
    }

    @Test fun whenRulesAreFullRestoringStillWorksWithoutOverwritingOthers() {
        val full = (1..BrowserDetectionRules.LIMIT).map { "https://site$it.example" }.toSet()
        assertEquals(full, BrowserDetectionRules.change(full, "https://one-more.example", false))
        assertEquals(full - "https://site1.example",
            BrowserDetectionRules.change(full, "https://site1.example/a", true))
        assertEquals(full, BrowserDetectionRules.change(full, "http://site1.example", true))
    }
}
