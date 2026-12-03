package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserSiteDownloadConsentTest {
    @Test fun confirmationIsOnlyValidOnTheUnchangedVisiblePage() {
        val consent = BrowserSiteDownloadConsent("https://example.com/player", 7)
        assertTrue(consent.stillOnPage("https://example.com/player", 7, true))
        assertFalse(consent.stillOnPage("https://example.com/other", 7, true))
        assertFalse(consent.stillOnPage("https://example.com/player", 8, true))
        assertFalse(consent.stillOnPage("https://example.com/player", 7, false))
        assertFalse(BrowserSiteDownloadConsent("file:///player", 7).stillOnPage("file:///player", 7, true))
    }
    @Test fun browserMetadataProbeRequiresExplicitApprovalForThatExactUrl() {
        assertFalse(canProbeDownloadMetadata(false, null, "https://example.com/video"))
        assertFalse(canProbeDownloadMetadata(false, "https://example.com/video", "https://example.com/next"))
        assertTrue(canProbeDownloadMetadata(false, "https://example.com/video", " https://example.com/video "))
        assertTrue(canProbeDownloadMetadata(true, null, "https://example.com/video"))
    }
}
