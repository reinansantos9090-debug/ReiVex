package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserP0SecurityPolicyTest {
    @Test fun privateEntryDoesNotResolveAnImplicitPage() {
        assertNull(BrowserPrivacyPolicy.privateAddress("", BrowserSearchEngine.GOOGLE))
        assertNull(BrowserPrivacyPolicy.privateAddress("  ", BrowserSearchEngine.GOOGLE))
        assertNull(BrowserPrivacyPolicy.privateAddress("about:blank", BrowserSearchEngine.GOOGLE))
    }

    @Test fun privatePrefersHttpsAndLetsExplicitHttpReachTheWarningPolicy() {
        assertEquals("https://example.com/path", BrowserPrivacyPolicy.privateAddress("example.com/path", BrowserSearchEngine.BING))
        assertEquals("https://www.bing.com/search?q=a+pesquisa", BrowserPrivacyPolicy.privateAddress("a pesquisa", BrowserSearchEngine.BING))
        assertEquals("http://example.com", BrowserPrivacyPolicy.privateAddress("http://example.com", BrowserSearchEngine.BING))
        assertNull(BrowserPrivacyPolicy.privateAddress("http://user:password@example.com", BrowserSearchEngine.BING))
        assertNull(BrowserPrivacyPolicy.privateAddress("http://example.com:0", BrowserSearchEngine.BING))
        assertNull(BrowserPrivacyPolicy.privateAddress("https://bad user@example.com", BrowserSearchEngine.BING))
        assertNull(BrowserPrivacyPolicy.privateAddress("https://user:password@example.com", BrowserSearchEngine.BING))
    }

    @Test fun permissionOriginsNormalizeDefaultPortsButSeparateOtherPorts() {
        assertEquals("https://example.com", BrowserPrivacyPolicy.secureOrigin("https://ExAmPle.com:443/path?q=1"))
        assertEquals("https://example.com:8443", BrowserPrivacyPolicy.secureOrigin("https://example.com:8443/path"))
        assertEquals("https://[2001:db8::8]:8443", BrowserPrivacyPolicy.secureOrigin("https://[2001:db8::8]:8443/path"))
        assertNull(BrowserPrivacyPolicy.secureOrigin("http://example.com"))
        assertNull(BrowserPrivacyPolicy.secureOrigin("https://someone@example.com"))
    }

    @Test fun restorationDoesNotPersistAuthenticatedOrPossiblySignedLinks() {
        assertEquals("https://example.com/docs", BrowserPrivacyPolicy.restorableAddress("https://example.com/docs", false))
        assertNull(BrowserPrivacyPolicy.restorableAddress("https://example.com/docs?token=x", false))
        assertNull(BrowserPrivacyPolicy.restorableAddress("https://example.com/docs#token=x", false))
        assertNull(BrowserPrivacyPolicy.restorableAddress("https://example.com/docs", true))
    }
}
