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
    @Test fun lowBatteryConstraintPausesAtTwentyPercentAndFailsClosedWhenUnknown() {
        assertEquals(DownloadRequirement.LOW_BATTERY,
            blockedDownloadRequirement(false,false,false,false,pauseOnLowBattery=true,batteryPercent=null))
        assertEquals(DownloadRequirement.LOW_BATTERY,
            blockedDownloadRequirement(false,false,false,false,pauseOnLowBattery=true,batteryPercent=19))
        assertNull(blockedDownloadRequirement(false,false,false,false,pauseOnLowBattery=true,batteryPercent=20))
        assertNull(blockedDownloadRequirement(false,false,false,true,pauseOnLowBattery=true,batteryPercent=5))
        assertNull(blockedDownloadRequirement(false,false,false,false,batteryPercent=1))
    }
    @Test fun vpnConstraintRequiresAndroidToReportAnActiveVpnAndIsOptIn() {
        assertEquals(DownloadRequirement.VPN,
            blockedDownloadRequirement(false,false,false,false,requireVpn=true,vpnActive=false))
        assertNull(blockedDownloadRequirement(false,false,false,false,requireVpn=true,vpnActive=true))
        assertNull(blockedDownloadRequirement(false,false,false,false,vpnActive=false))
    }
    @Test fun perFileConnectionsOverrideOnlySupportedValuesAndPreserveExistingDefaults() {
        assertEquals(4,downloadConnectionCount(null,0))
        assertEquals(8,downloadConnectionCount("8",0))
        assertEquals(1,downloadConnectionCount("8",1))
        assertEquals(16,downloadConnectionCount("2",16))
        assertEquals(2,downloadConnectionCount("2",-4))
        assertEquals(16,downloadConnectionCount("999",99))
    }
    @Test fun thresholdDoesNotSplitSmallOrUnknownFilesAndPreservesCurrentDefault() {
        val mib = 1024L * 1024L
        assertFalse(meetsDownloadSplitThreshold(-1L, "4"))
        assertFalse(meetsDownloadSplitThreshold(4*mib-1, null))
        assertTrue(meetsDownloadSplitThreshold(4*mib, null))
        assertFalse(meetsDownloadSplitThreshold(15*mib, "16"))
        assertTrue(meetsDownloadSplitThreshold(16*mib, "16"))
        assertTrue(meetsDownloadSplitThreshold(4*mib, "not-a-setting"))
    }
}
