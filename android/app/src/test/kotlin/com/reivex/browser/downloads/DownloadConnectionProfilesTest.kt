package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadConnectionProfilesTest {
    @Test fun choosesOnlyConfirmedSingleTransportAndPreservesLegacyDefault() {
        assertEquals(DownloadConnectionScope.LEGACY, DownloadConnectionScope.read(null))
        assertEquals(4, downloadConnectionProfileValue(false, false, 16, 1, 4))
        assertEquals(4, downloadConnectionProfileValue(true, true, 16, 1, 4))
        assertEquals(16, downloadConnectionProfileValue(true, false, 16, 1, 4))
        assertEquals(1, downloadConnectionProfileValue(false, true, 16, 1, 4))
        assertNull(downloadedPositiveNetworkChoice("17", 1..5))
        assertEquals(0, downloadedPositiveNetworkChoice("0", listOf(0, 3, 5)))
    }

    @Test fun mobileOnlyRejectsUnknownAndNeverOverridesOtherRestrictions() {
        assertEquals(DownloadRequirement.CELLULAR, blockedDownloadRequirement(false, false,
            false, false, cellularOnly = true, cellular = false))
        assertEquals(DownloadRequirement.CELLULAR, blockedDownloadRequirement(false, false,
            false, false, wifi = true, cellularOnly = true, cellular = true))
        assertEquals(DownloadRequirement.CHARGING, blockedDownloadRequirement(false, false,
            true, false, cellularOnly = true, cellular = true))
        assertNull(blockedDownloadRequirement(false, false, false, false,
            cellularOnly = true, cellular = true))
    }
}
