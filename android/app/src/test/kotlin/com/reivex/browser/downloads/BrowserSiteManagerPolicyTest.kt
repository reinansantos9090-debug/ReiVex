package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSiteManagerPolicyTest {
    @Test fun managerListsOnlyCanonicalSavedOriginsAndNoPathOrSecret() {
        assertEquals(
            listOf("https://example.org", "https://example.org:8443", "https://other.example"),
            BrowserSiteManagerPolicy.savedOrigins(
                setOf("https://example.org|D", "https://secret.example/private?key=sensitive|D", "http://insecure.example|M"),
                setOf("https://other.example|115", "https://not-a-rule.example|80"),
                setOf("https://example.org:8443", "https://example.org", "https://user:pass@private.example"),
            ),
        )
    }

    @Test fun currentPagePickOnlyCarriesOriginAndDoesNotExposeQueryOrFragment() {
        assertEquals("https://example.org", BrowserSiteManagerPolicy.addressOrigin("https://example.org/private?session=value#fragment"))
        assertNull(BrowserSiteManagerPolicy.addressOrigin("https://user:pass@example.org"))
        assertNull(BrowserSiteManagerPolicy.addressOrigin("http://example.org"))
    }

    @Test fun managerCannotMutateFromPrivateOrDifferentProfileOrStaleView() {
        val scope = BrowserSiteManagerPolicy.Scope("profile-one", "tab-one")
        assertTrue(scope.canEdit("profile-one", "tab-one", "profile-one", true, false))
        assertFalse(scope.canEdit("profile-one", "tab-one", "profile-two", true, false))
        assertFalse(scope.canEdit("profile-one", "tab-two", "profile-one", true, false))
        assertFalse(scope.canEdit("profile-one", "tab-one", null, true, false))
        assertFalse(scope.canEdit("profile-one", "tab-one", "profile-one", false, false))
        assertFalse(scope.canEdit("profile-one", "tab-one", "profile-one", true, true))
    }

    @Test fun permissionsCanBeRevokedWithoutVisitButNeverGrantedToAnotherOrigin() {
        assertTrue(BrowserSiteManagerPolicy.mayChangeException("https://example.org", false, null))
        assertFalse(BrowserSiteManagerPolicy.mayChangeException("https://example.org", true, "https://example.org:8443"))
        assertFalse(BrowserSiteManagerPolicy.mayChangeException("https://example.org", true, "https://example.org/private"))
        assertTrue(BrowserSiteManagerPolicy.mayChangeException("https://example.org", true, "https://example.org"))
        assertFalse(BrowserSiteManagerPolicy.mayChangeException("https://example.org/private", false, null))
    }
}
