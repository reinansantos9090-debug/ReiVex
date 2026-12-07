package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNetworkRatePolicyTest {
    @Test fun onlyExplicitSupportedChoicesSupplyAnAdditionalRate() {
        assertEquals(512L * 1024, readDownloadNetworkRate("512"))
        listOf(null, "0", "13", "-1", "99999999999999999", "1.5").forEach {
            assertEquals(0L, readDownloadNetworkRate(it))
        }
    }

    @Test fun wifiAndMobileDoNotChangeEachOthersLimit() {
        assertEquals(2_048L, effectiveDownloadNetworkLimit(0, 2_048, 512, true, false, false))
        assertEquals(512L, effectiveDownloadNetworkLimit(0, 2_048, 512, false, true, false))
        assertEquals(0L, effectiveDownloadNetworkLimit(0, 2_048, 512, false, false, false))
    }

    @Test fun refusesToRaiseExistingLimitAndTreatsDualOrHiddenTransportConservatively() {
        assertEquals(256L, effectiveDownloadNetworkLimit(256, 2_048, 512, true, false, false))
        assertEquals(512L, effectiveDownloadNetworkLimit(0, 2_048, 512, true, true, false))
        assertEquals(512L, effectiveDownloadNetworkLimit(1_024, 2_048, 512, false, false, true))
        assertEquals(2_048L, effectiveDownloadNetworkLimit(0, 2_048, 0, false, false, true))
        assertEquals(1_024L, effectiveDownloadNetworkLimit(1_024, 0, 0, false, false, true))
    }
}
