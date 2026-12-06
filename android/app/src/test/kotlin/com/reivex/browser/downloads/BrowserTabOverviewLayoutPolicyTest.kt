package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabOverviewLayoutPolicyTest {
    @Test fun unknownOrMissingPreferenceKeepsExistingGridDefault() {
        assertEquals(BrowserTabOverviewLayout.GRID, BrowserTabOverviewLayoutPolicy.decode(null))
        assertEquals(BrowserTabOverviewLayout.GRID, BrowserTabOverviewLayoutPolicy.decode("future-value"))
        assertEquals("grid", BrowserTabOverviewLayoutPolicy.encode(BrowserTabOverviewLayout.GRID))
    }

    @Test fun compactModeRoundTrips() {
        assertEquals(BrowserTabOverviewLayout.COMPACT, BrowserTabOverviewLayoutPolicy.decode("compact"))
        assertEquals("compact", BrowserTabOverviewLayoutPolicy.encode(BrowserTabOverviewLayout.COMPACT))
    }

    @Test fun privateOverviewAlwaysUsesNeutralGridAndCannotPersist() {
        assertEquals(BrowserTabOverviewLayout.GRID,
            BrowserTabOverviewLayoutPolicy.forSession(BrowserTabOverviewLayout.COMPACT, privateMode = true))
        assertTrue(BrowserTabOverviewLayoutPolicy.canPersist(privateMode = false))
        assertFalse(BrowserTabOverviewLayoutPolicy.canPersist(privateMode = true))
    }

    @Test fun preferenceKeyIsScopedByNormalProfileAndAbsentForPrivateSession() {
        val firstProfile = BrowserTabOverviewLayoutPolicy.preferenceKey("profile-a", privateMode = false)
        val secondProfile = BrowserTabOverviewLayoutPolicy.preferenceKey("profile-b", privateMode = false)
        assertTrue(firstProfile != secondProfile)
        assertEquals(null, BrowserTabOverviewLayoutPolicy.preferenceKey("profile-a", privateMode = true))
        assertEquals(null, BrowserTabOverviewLayoutPolicy.preferenceKey("", privateMode = false))
    }
}
