package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserShareRouteTest {
    @Test fun explicitBrowserChoiceWinsEvenWhenDownloadPreferenceIsOn() {
        assertFalse(BrowserShareRoute.preferDownload(BrowserShareRoute.BROWSER_SHARE_ALIAS, true))
        assertFalse(BrowserShareRoute.preferDownload(BrowserShareRoute.BROWSER_SHARE_ALIAS, false))
    }

    @Test fun existingDownloadPreferenceStillAppliesToLegacyRoutes() {
        assertTrue(BrowserShareRoute.preferDownload("com.reivex.browser.downloads.DownloadBrowserActivity", true))
        assertTrue(BrowserShareRoute.preferDownload(null, true))
        assertFalse(BrowserShareRoute.preferDownload(null, false))
    }
}
