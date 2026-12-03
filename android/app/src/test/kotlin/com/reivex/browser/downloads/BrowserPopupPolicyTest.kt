package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserPopupPolicyTest {
    private val page = "https://player.example/watch"

    @Test fun unknownExternalPopupIsDroppedRatherThanOpeningAnything() {
        assertFalse(mayOpenBrowserPopup(page, page, "https://external.example/", blocked = false,
            related = false, verified = false, allowed = false))
    }

    @Test fun adFilterOverridesEvenSavedPermissionOrVerificationHint() {
        assertFalse(mayOpenBrowserPopup(page, page, "https://ad.example/", blocked = true,
            related = true, verified = true, allowed = true))
    }

    @Test fun actualSitePermissionAndRelatedNavigationStillWorkButNotFromObsoletePage() {
        assertTrue(mayOpenBrowserPopup(page, page, "https://login.example/", false, false, false, true))
        assertTrue(mayOpenBrowserPopup(page, page, "https://player.example/info", false, true, false, false))
        assertFalse(mayOpenBrowserPopup(page, "https://player.example/other", "https://login.example/",
            false, false, true, true))
        assertFalse(mayOpenBrowserPopup(page, page, "file:///sdcard/test", false, false, false, true))
    }
}
