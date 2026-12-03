package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadTransferRequirementsTest {
    @Test fun networkCostAndChargingAreIndependentOptInRequirements() {
        assertNull(blockedDownloadRequirement(false,false,false,false))
        assertEquals(DownloadRequirement.UNMETERED,blockedDownloadRequirement(true,false,false,true))
        assertNull(blockedDownloadRequirement(true,true,false,false))
        assertEquals(DownloadRequirement.CHARGING,blockedDownloadRequirement(false,false,true,false))
        assertEquals(DownloadRequirement.CHARGING,blockedDownloadRequirement(true,true,true,false))
        assertNull(blockedDownloadRequirement(true,true,true,true))
    }
    @Test fun perFileConnectionsOverrideOnlySupportedValuesAndPreserveExistingDefaults() {
        assertEquals(4,downloadConnectionCount(null,0))
        assertEquals(8,downloadConnectionCount("8",0))
        assertEquals(1,downloadConnectionCount("8",1))
        assertEquals(16,downloadConnectionCount("2",16))
        assertEquals(2,downloadConnectionCount("2",-4))
        assertEquals(16,downloadConnectionCount("999",99))
    }
}
