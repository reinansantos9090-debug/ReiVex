package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserConnectionDetailsPolicyTest {
    @Test fun httpIsReportedAsUnencryptedWithoutCertificateFacts() {
        val result = BrowserConnectionDetailsPolicy.inspect("http://Example.org:80/a?q=secret", null)!!
        assertEquals("http://example.org", result.origin)
        assertFalse(result.encrypted)
        assertFalse(result.certificateAvailable)
    }

    @Test fun httpsWithoutCertificateDoesNotInventCertificateData() {
        val result = BrowserConnectionDetailsPolicy.inspect("https://example.org/path", null)!!
        assertTrue(result.encrypted)
        assertFalse(result.certificateAvailable)
        assertNull(result.issuer)
    }

    @Test fun httpsCertificateFieldsAreOptionalAndBounded() {
        val details = BrowserConnectionDetailsPolicy.inspect("https://example.org:8443/path", BrowserCertificateFacts(
            subject = "  CN=site\nO=Example  ", issuer = "CA", validFrom = null, validUntil = "date",
        ))!!
        assertEquals("https://example.org:8443", details.origin)
        assertEquals("CN=site O=Example", details.subject)
        assertEquals("CA", details.issuer)
        assertNull(details.validFrom)
        assertEquals("date", details.validUntil)
        assertNull(BrowserConnectionDetailsPolicy.inspect("https://user:pass@example.org", null))
    }

    @Test fun onlyWebOriginsAndSafeCertificateTextAreExposed() {
        assertNull(BrowserConnectionDetailsPolicy.origin("file:///secret"))
        assertNull(BrowserConnectionDetailsPolicy.origin("https://example.org:65536/p"))
        assertEquals("https://[2001:db8::1]", BrowserConnectionDetailsPolicy.origin("https://[2001:db8::1]/#a"))
        val details = BrowserConnectionDetailsPolicy.inspect(
            "https://example.org", BrowserCertificateFacts(issuer = "CA\u202E www", subject = "a".repeat(200)),
        )!!
        assertEquals("CA  www", details.issuer)
        assertEquals(180, details.subject?.length)
    }

    @Test fun failedOrStaleDocumentStateCannotBeInspected() {
        val committed = BrowserConnectionState(true, true, true, false, true, true)
        assertTrue(BrowserConnectionDetailsPolicy.canInspect(committed))
        assertFalse(BrowserConnectionDetailsPolicy.canInspect(committed.copy(failed = true)))
        assertFalse(BrowserConnectionDetailsPolicy.canInspect(committed.copy(sameEpoch = false)))
        assertFalse(BrowserConnectionDetailsPolicy.canInspect(committed.copy(sameUrl = false)))
        assertFalse(BrowserConnectionDetailsPolicy.canInspect(committed.copy(visibleWebView = false)))
        assertFalse(BrowserConnectionDetailsPolicy.canInspect(committed.copy(normalProfile = false)))
    }
}
