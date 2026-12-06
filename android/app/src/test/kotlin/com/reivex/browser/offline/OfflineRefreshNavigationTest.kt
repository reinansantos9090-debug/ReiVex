package com.reivex.browser.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRefreshNavigationTest {
    private val address = "https://example.org/article"
    private val request = OfflineRefreshNavigation("work", "ab".repeat(16), address, "tab-1", false)

    @Test fun requiresTheExactLoadedPageAndProfile() {
        assertTrue(request.canCapture("work", "tab-1", address, true, true, false))
        assertFalse(request.canCapture("private", "tab-1", address, false, true, false))
        assertFalse(request.canCapture("default", "tab-1", address, true, true, false))
        assertFalse(request.canCapture("work", "tab-2", address, true, true, false))
        assertFalse(request.canCapture("work", "tab-1", null, true, true, false))
        assertFalse(request.canCapture("work", "tab-1", "$address/login", true, true, false))
        assertFalse(request.canCapture("work", "tab-1", "$address?next=other", true, true, false))
        assertFalse(request.canCapture("work", "tab-1", address, true, false, false))
    }

    @Test fun articleAndFullPageTypesCannotSilentlyReplaceOneAnother() {
        assertFalse(request.canCapture("work", "tab-1", address, true, true, true))
        assertTrue(request.copy(articleOnly = true).canCapture("work", "tab-1", address, true, true, true))
        assertFalse(request.copy(articleOnly = true).canCapture("work", "tab-1", address, true, true, false))
    }
}
