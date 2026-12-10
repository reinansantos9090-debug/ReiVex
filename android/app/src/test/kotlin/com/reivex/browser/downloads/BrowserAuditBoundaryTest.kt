package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserAuditBoundaryTest {
    @Test fun invalidPortsAreRejectedWithoutBlockingHttpOrLocalhost() {
        assertNull(validatedBrowserPage("https://example.com:0/"))
        assertNull(validatedBrowserPage("https://example.com:65536/"))
        assertEquals("http://localhost:8080/", validatedBrowserPage("http://localhost:8080/"))
        assertEquals("https://example.com/", validatedBrowserPage("https://example.com/"))
    }

    @Test fun popupRefererDoesNotExposePathQueryOrFragment() {
        val source = "https://example.com:8443/private?token=fixture#secret"
        assertEquals(mapOf("Referer" to "https://example.com:8443/"),
            browserPopupHeaders(source, "https://other.example/file"))
        assertEquals(mapOf("Referer" to "https://example.com:8443/"),
            browserPopupHeaders(source, "https://example.com:8443/next"))
        assertTrue(browserPopupHeaders(source, "http://other.example/").isEmpty())
        assertTrue(browserPopupHeaders(source, "file:///tmp/test").isEmpty())
        assertEquals(mapOf("Referer" to "http://localhost:8080/"),
            browserPopupHeaders("http://localhost:8080/page?x=1", "http://localhost:8080/next"))
    }
}
