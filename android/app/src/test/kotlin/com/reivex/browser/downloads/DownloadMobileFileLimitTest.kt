package com.reivex.browser.downloads

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class DownloadMobileFileLimitTest {
    @Test fun onlyTrustsSizeFromCurrentDirectResponse() {
        assertEquals(99L, verifiedMobileResponseSize(200, "99", null, 0, null))
        assertNull(verifiedMobileResponseSize(200, "99", null, 0, "chunked"))
        assertNull(verifiedMobileResponseSize(200, "99, 99", null, 0, null))
        assertNull(verifiedMobileResponseSize(200, null, null, 0, null))
        val range = DownloadHttp.Range(500, 999, 1000)
        assertEquals(1000L, verifiedMobileResponseSize(206, "500", range, 500, null))
        assertNull(verifiedMobileResponseSize(200, "500", range, 0, null))
        assertNull(verifiedMobileResponseSize(206, "499", range, 500, null))
        assertNull(verifiedMobileResponseSize(206, "500", range, 0, null))
        assertNull(verifiedMobileResponseSize(206, "500", null, 500, null))
        assertNull(verifiedMobileResponseSize(416, null, null, 500, null))
    }

    @Test fun waitsWithoutTransferringBodyOnlyForActiveLimitAndRestrictedTransport() {
        assertFalse(mobileFileSizeBlocked(0, true, null))
        assertFalse(mobileFileSizeBlocked(100, false, null))
        assertFalse(mobileFileSizeBlocked(100, true, 100))
        assertTrue(mobileFileSizeBlocked(100, true, 101))
        assertTrue(mobileFileSizeBlocked(100, true, null))
        assertTrue(restrictMobileFileSize(cellular = true, wifi = true, ethernet = false))
        assertTrue(restrictMobileFileSize(cellular = false, wifi = false, ethernet = false))
        assertFalse(restrictMobileFileSize(cellular = false, wifi = true, ethernet = false))
        assertFalse(restrictMobileFileSize(cellular = false, wifi = false, ethernet = true))
    }

    @Test fun activeGuardObservesTransportChangesWithoutPollingEveryBuffer() {
        var elapsed = 0L
        var restricted = false
        var reads = 0
        val guard = MobileFileSizeGuard(100, { elapsed }) { reads++; restricted }
        guard.check(200, immediately = true)
        elapsed = 249
        restricted = true
        guard.check(200)
        assertEquals(1, reads)
        elapsed = 250
        val waiting = assertThrows(MobileFileSizeDeferred::class.java) { guard.check(200) }
        assertEquals(200L, waiting.verifiedSize)
        assertEquals(2, reads)
        guard.check(50)
        assertEquals(2, reads)
    }

    @Test fun sameSourceDurableHoldObeysLatestCapAndPreservesQueueProgress() {
        val row = JSONObject().put("signature", "original").put("generation", 2)
            .put("bytes", 123).put("state", "DOWNLOADING")
        recordMobileFileSizeHold(row, 1_000)
        assertEquals("WAITING", row.getString("state"))
        assertEquals(123L, row.getLong("bytes"))
        assertTrue(row.isWaitingForMobileFileSize(999, true))
        assertFalse(row.isWaitingForMobileFileSize(1000, true))
        assertFalse(row.isWaitingForMobileFileSize(999, false))
        assertFalse(row.isWaitingForMobileFileSize(0, true))
        row.put("signature", "new")
        assertFalse(row.isWaitingForMobileFileSize(999, true))
        recordMobileFileSizeHold(row, null)
        assertTrue(row.isWaitingForMobileFileSize(Long.MAX_VALUE, true))
        row.put("generation", 3)
        assertFalse(row.isWaitingForMobileFileSize(999, true))
    }
}
