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
    @Test fun simultaneousNetworkPowerBatteryAndVpnRequirementsCompose() {
        fun blocked(
            wifi: Boolean = true,
            unmetered: Boolean = true,
            chargingOnly: Boolean = true,
            charging: Boolean = false,
            vpnActive: Boolean = true,
        ) = blockedDownloadRequirement(
            unmeteredOnly = true, unmetered = unmetered, chargingOnly = chargingOnly, charging = charging,
            wifiOnly = true, wifi = wifi, pauseOnLowBattery = true, batteryPercent = 10,
            requireVpn = true, vpnActive = vpnActive,
        )

        assertEquals(DownloadRequirement.WIFI, blocked(wifi = false, unmetered = false, vpnActive = false))
        assertEquals(DownloadRequirement.UNMETERED, blocked(unmetered = false, vpnActive = false))
        assertEquals(DownloadRequirement.CHARGING, blocked())
        assertEquals(DownloadRequirement.LOW_BATTERY, blocked(chargingOnly = false))
        assertEquals(DownloadRequirement.VPN, blocked(charging = true, vpnActive = false))
        assertNull(blocked(charging = true))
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
        assertEquals(32,downloadConnectionCount("32",0))
        assertEquals(32,downloadConnectionCount("999",99))
        assertEquals(2,downloadConnectionCount("2",-4))
    }
    @Test fun aCoherentInitialPartialResponseProvesRangeSupportWithoutTheHintHeader() {
        val range = DownloadHttp.range("bytes 0-99/100")
        assertTrue(serverConfirmsParallelRanges(206,null,range,100,100))
        assertFalse(serverConfirmsParallelRanges(206,null,range,100,99))
        assertFalse(serverConfirmsParallelRanges(206,null,DownloadHttp.range("bytes 1-99/100"),100,99))
        assertFalse(serverConfirmsParallelRanges(206,null,DownloadHttp.range("bytes 0-99/101"),100,100))
        assertFalse(serverConfirmsParallelRanges(200,null,null,100,100))
        assertTrue(serverConfirmsParallelRanges(200,"bytes",null,100,100))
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

    @Test fun configurableBatteryThresholdStillHonorsChargingAndDefault() {
        assertEquals(20, readDownloadBatteryThreshold(null))
        assertEquals(20, readDownloadBatteryThreshold("101"))
        assertEquals(20, readDownloadBatteryThreshold("35"))
        assertEquals(40, readDownloadBatteryThreshold("40"))
        fun blocked(charging: Boolean, capacity: Int?, enabled: Boolean = true) =
            blockedDownloadRequirement(false, false, false, charging, pauseOnLowBattery = enabled,
                batteryPercent = capacity, lowBatteryThreshold = 40)
        assertEquals(DownloadRequirement.LOW_BATTERY, blocked(false, 39))
        assertEquals(DownloadRequirement.LOW_BATTERY, blocked(false, null))
        assertNull(blocked(false, 40))
        assertNull(blocked(true, 10))
        assertNull(blocked(false, 10, enabled = false))
    }
}
