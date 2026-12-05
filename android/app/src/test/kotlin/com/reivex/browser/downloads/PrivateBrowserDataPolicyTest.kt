package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBrowserDataPolicyTest {
    private val temporary = "reivex-private-bf52bf72-873c-42ae-8a5c-4ee24829d15a"

    @Test fun cookiePermissionRequiresAnIsolatedTemporaryProfileAndSupportedPurge() {
        assertTrue(PrivateBrowserDataPolicy.allowFirstPartyCookies(temporary, true))
        assertFalse(PrivateBrowserDataPolicy.allowFirstPartyCookies(temporary, false))
        assertFalse(PrivateBrowserDataPolicy.allowFirstPartyCookies("Default", true))
        assertFalse(PrivateBrowserDataPolicy.allowFirstPartyCookies("reivex-private-user", true))
    }

    @Test fun recoveryNeverSweepsPersistentOrLookalikeProfiles() {
        assertTrue(PrivateBrowserDataPolicy.isTemporaryProfile(temporary))
        assertFalse(PrivateBrowserDataPolicy.isTemporaryProfile("reivex-profile-bf52bf72-873c-42ae-8a5c-4ee24829d15a"))
        assertFalse(PrivateBrowserDataPolicy.isTemporaryProfile(temporary + "-backup"))
        assertFalse(PrivateBrowserDataPolicy.isTemporaryProfile("reivex-private-1-2-3-4-5"))
    }
}
