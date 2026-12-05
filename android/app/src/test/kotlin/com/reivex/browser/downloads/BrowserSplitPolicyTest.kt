package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserSplitPolicyTest {
    @Test fun explicitAddressKeepsEncodedPathAndRejectsUnsafeSchemes() {
        assertEquals("https://example.test:8443/a%2Fb?name=x%2By#part",
            BrowserSplitPolicy.address("example.test:8443/a%2Fb?name=x%2By#part"))
        assertEquals("https://example.test", BrowserSplitPolicy.address(" HTTPS://example.test "))
        for (address in listOf("http://example.test", "file:///sdcard/x", "content://other/document/1",
            "intent://example.test", "javascript:alert(1)", "https://user@example.test",
            "https://example.test:0", "https://example.test:65536", "https://exa mple.test",
            "https://example.test/\u202efile", "a b", "")) {
            assertNull(address, BrowserSplitPolicy.address(address))
        }
    }

    @Test fun blocksMainFramePostAndDisallowedSubresources() {
        assertTrue(BrowserSplitPolicy.permitsRequest("https://example.test/next", "GET", true))
        assertFalse(BrowserSplitPolicy.permitsRequest("https://example.test/post", "POST", true))
        assertFalse(BrowserSplitPolicy.permitsRequest("http://example.test/redirect", "GET", true))
        assertFalse(BrowserSplitPolicy.permitsRequest("file:///sdcard/x", "GET", false))
        assertTrue(BrowserSplitPolicy.permitsRequest("https://example.test/style.css", "GET", false))
    }

    @Test fun sessionCanOnlyReturnToTheSameLiveNormalTabAndView() {
        val view = Any()
        val session = BrowserSplitSession("named", "tab-1", view)
        assertTrue(session.isCurrent("named", "tab-1", view, true))
        assertFalse(session.isCurrent("default", "tab-1", view, true))
        assertFalse(session.isCurrent("named", "tab-2", view, true))
        assertFalse(session.isCurrent("named", "tab-1", Any(), true))
        assertFalse(session.isCurrent("named", "tab-1", view, false))
    }

    @Test fun unsupportedOrUnverifiedNamedProfileDoesNotFallback() {
        var called = false
        assertFalse(BrowserSplitPolicy.bindNamedProfile("work", false) { called = true; true })
        assertFalse(BrowserSplitPolicy.bindNamedProfile(null, true) { called = true; true })
        assertFalse(called)
        assertFalse(BrowserSplitPolicy.bindNamedProfile("work", true) { it == "default" })
        assertTrue(BrowserSplitPolicy.bindNamedProfile("work", true) { it == "work" })
    }

    @Test fun viewportAllocatesEveryPixelAndKeepsPrimaryFullWhenClosed() {
        assertEquals(BrowserSplitPolicy.Size(399, 900),
            BrowserSplitPolicy.primarySize(399, 900, 700, split = false))
        assertEquals(BrowserSplitPolicy.Size(399, 450),
            BrowserSplitPolicy.primarySize(399, 901, 700, split = true))
        assertEquals(BrowserSplitPolicy.Size(400, 500),
            BrowserSplitPolicy.primarySize(801, 500, 700, split = true))
    }
}
