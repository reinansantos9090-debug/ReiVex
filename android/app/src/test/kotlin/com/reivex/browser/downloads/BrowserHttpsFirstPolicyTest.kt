package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserHttpsFirstPolicyTest {
    @Test fun appLoadUpgradesHttpPreservingRawComponents() {
        assertEquals(
            "https://example.com/a%2Fb?q=x%26y#part%2Ftwo",
            BrowserHttpsFirstPolicy.forAppLoad(
                "http://example.com/a%2Fb?q=x%26y#part%2Ftwo", true, false,
            ),
        )
    }

    @Test fun defaultPortIsRemovedAndCustomPortIsPreserved() {
        assertEquals(
            "https://example.com/a",
            BrowserHttpsFirstPolicy.forAppLoad("http://example.com:80/a", true, false),
        )
        assertEquals(
            "https://example.com:8443/a?q=1",
            BrowserHttpsFirstPolicy.forAppLoad("http://example.com:8443/a?q=1", true, false),
        )
    }

    @Test fun clickedHttpLinkFromHttpsPageIsUpgradedNotPrompted() {
        assertEquals(
            BrowserHttpsFirstPolicy.Decision.UpgradeToHttps("https://target.example/path"),
            BrowserHttpsFirstPolicy.forWebViewRequest(
                "http://target.example/path", "GET", true, false, true, false,
            ),
        )
    }

    @Test fun onlyExplicitHttpRedirectGetsConfirmation() {
        assertEquals(
            BrowserHttpsFirstPolicy.Decision.ConfirmHttpRedirect("http://target.example/path"),
            BrowserHttpsFirstPolicy.forWebViewRequest(
                "http://target.example/path", "GET", true, true, true, false,
            ),
        )
    }

    @Test fun nonGetPrivateDisabledSubframeAndInvalidUrlsAreNotRewritten() {
        val invalid = listOf(
            "javascript:alert(1)", "data:text/plain,hi", "file:///tmp/page",
            "ftp://example.com/a", "http:///no-host", "http://user@example.com/",
            "http://example.com:0/", "http://example.com:65536/", "http://exa mple.com/",
        )
        invalid.forEach {
            assertEquals(it, BrowserHttpsFirstPolicy.forAppLoad(it, true, false))
        }
        assertEquals(
            BrowserHttpsFirstPolicy.Decision.PassThrough,
            BrowserHttpsFirstPolicy.forWebViewRequest(
                "http://example.com/", "POST", true, false, true, false,
            ),
        )
        assertEquals(
            BrowserHttpsFirstPolicy.Decision.PassThrough,
            BrowserHttpsFirstPolicy.forWebViewRequest(
                "http://example.com/", "GET", false, false, true, false,
            ),
        )
        assertEquals(
            "http://example.com/",
            BrowserHttpsFirstPolicy.forAppLoad("http://example.com/", true, true),
        )
        assertEquals(
            "http://example.com/",
            BrowserHttpsFirstPolicy.forAppLoad("http://example.com/", false, false),
        )
    }
}
