package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserHomeScreenShortcutTest {
    @Test fun acceptsLoadedHttpsPageAndUsesHostAsLabel() {
        val result = BrowserHomeScreenShortcut.prepare(
            "HTTPS://Example.COM:443/reading/page", true, false, DEFAULT_BROWSER_PROFILE_ID, false,
        )
        assertEquals(
            BrowserHomeScreenShortcut.Eligibility.Eligible(
                BrowserHomeScreenShortcut.Prepared("HTTPS://Example.COM:443/reading/page", "example.com"),
            ),
            result,
        )
    }

    @Test fun rejectsNonHttpsAndCredentials() {
        assertRejected("http://example.com/", BrowserHomeScreenShortcut.RejectReason.NOT_HTTPS)
        assertRejected("https://user:pass@example.com/", BrowserHomeScreenShortcut.RejectReason.CREDENTIALS)
    }

    @Test fun rejectsQueryAndFragmentEvenWhenOtherwiseEligible() {
        assertRejected("https://example.com/path?campaign=x", BrowserHomeScreenShortcut.RejectReason.QUERY_OR_FRAGMENT)
        assertRejected("https://example.com/path#section", BrowserHomeScreenShortcut.RejectReason.QUERY_OR_FRAGMENT)
    }

    @Test fun rejectsLocalhostAndLoopback() {
        assertRejected("https://localhost/", BrowserHomeScreenShortcut.RejectReason.LOCAL_HOST)
        assertRejected("https://dev.localhost/page", BrowserHomeScreenShortcut.RejectReason.LOCAL_HOST)
        assertRejected("https://127.0.0.1/page", BrowserHomeScreenShortcut.RejectReason.LOCAL_HOST)
        assertRejected("https://[::1]/page", BrowserHomeScreenShortcut.RejectReason.LOCAL_HOST)
    }

    @Test fun rejectsSensitiveRoutesIncludingEncodedSegments() {
        assertRejected("https://example.com/account/profile", BrowserHomeScreenShortcut.RejectReason.SENSITIVE_ROUTE)
        assertRejected("https://example.com/%6Cogin", BrowserHomeScreenShortcut.RejectReason.SENSITIVE_ROUTE)
    }

    @Test fun rejectsPrivateNamedUnloadedAndDownloadContexts() {
        assertEquals(
            BrowserHomeScreenShortcut.Eligibility.Rejected(BrowserHomeScreenShortcut.RejectReason.PRIVATE_MODE),
            prepare(privateMode = true),
        )
        assertEquals(
            BrowserHomeScreenShortcut.Eligibility.Rejected(BrowserHomeScreenShortcut.RejectReason.NON_DEFAULT_PROFILE),
            prepare(profileId = "work"),
        )
        assertEquals(
            BrowserHomeScreenShortcut.Eligibility.Rejected(BrowserHomeScreenShortcut.RejectReason.NOT_LOADED),
            prepare(loaded = false),
        )
        assertEquals(
            BrowserHomeScreenShortcut.Eligibility.Rejected(BrowserHomeScreenShortcut.RejectReason.DIRECT_DOWNLOAD),
            prepare(directDownload = true),
        )
    }

    @Test fun rejectsControlCharactersAndOverlongInput() {
        assertRejected("https://example.com/a\nb", BrowserHomeScreenShortcut.RejectReason.EMPTY_OR_TOO_LONG)
        assertRejected("https://example.com/" + "a".repeat(2048), BrowserHomeScreenShortcut.RejectReason.EMPTY_OR_TOO_LONG)
    }

    @Test fun launcherRouteAcceptsOnlySafeViewInTheDefaultNormalProfile() {
        val url = "https://example.com/article"
        val view = "android.intent.action.VIEW"
        assertEquals(url, BrowserHomeScreenShortcut.routeAddress(view, url, DEFAULT_BROWSER_PROFILE_ID, false))
        assertNull(BrowserHomeScreenShortcut.routeAddress(view, url, "work", false))
        assertNull(BrowserHomeScreenShortcut.routeAddress(view, url, DEFAULT_BROWSER_PROFILE_ID, true))
        assertNull(BrowserHomeScreenShortcut.routeAddress("android.intent.action.SEND", url, DEFAULT_BROWSER_PROFILE_ID, false))
        assertNull(BrowserHomeScreenShortcut.routeAddress(view, "https://example.com/file.pdf", DEFAULT_BROWSER_PROFILE_ID, false))
        assertNull(BrowserHomeScreenShortcut.routeAddress(view, "https://accounts.example.com/page", DEFAULT_BROWSER_PROFILE_ID, false))
        assertNull(BrowserHomeScreenShortcut.routeAddress(view, "$url;state=x", DEFAULT_BROWSER_PROFILE_ID, false))
    }

    private fun assertRejected(url: String, reason: BrowserHomeScreenShortcut.RejectReason) {
        val result = BrowserHomeScreenShortcut.prepare(
            url, true, false, DEFAULT_BROWSER_PROFILE_ID, false,
        )
        assertTrue("Expected rejection $reason but got $result", result is BrowserHomeScreenShortcut.Eligibility.Rejected)
        assertEquals(reason, (result as BrowserHomeScreenShortcut.Eligibility.Rejected).reason)
    }

    private fun prepare(
        loaded: Boolean = true,
        privateMode: Boolean = false,
        profileId: String = DEFAULT_BROWSER_PROFILE_ID,
        directDownload: Boolean = false,
    ) = BrowserHomeScreenShortcut.prepare(
        "https://example.com/article", loaded, privateMode, profileId, directDownload,
    )
}
