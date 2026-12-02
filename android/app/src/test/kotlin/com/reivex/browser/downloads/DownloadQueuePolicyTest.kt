package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadQueuePolicyTest {
    @Test fun bodyReservationsUseOneSharedTimeline() {
        var ms = 100L
        val limiter = DownloadGlobalLimiter { ms }
        assertNull(limiter.reserve(65536))
        assertEquals(256 * 1024, limiter.readSize(256 * 1024))
        limiter.setLimit(256L * 1024L)
        assertEquals(64 * 1024, limiter.readSize(256 * 1024))
        assertEquals(350L, limiter.reserve(65536)!!.finishMillis)
        ms = 200L
        assertEquals(600L, limiter.reserve(65536)!!.finishMillis)
        ms = 800L
        assertEquals(1050L, limiter.reserve(65536)!!.finishMillis)
        limiter.setLimit(0)
        assertNull(limiter.reserve(65536))
        limiter.setLimit(1024L * 1024L)
        assertEquals(863L, limiter.reserve(65536)!!.finishMillis)
    }

    @Test fun startMustWaitForBothUserScheduleAndServerRetry() {
        assertTrue(downloadEligible(0, 0, 99))
        assertFalse(downloadEligible(100, 50, 99))
        assertFalse(downloadEligible(50, 100, 99))
        assertTrue(downloadEligible(100, 100, 100))
    }

    @Test fun corruptPreferencesDoNotThrottleOrCapRetries() {
        assertEquals(0L, readDownloadLimit("-1"))
        assertEquals(0L, readDownloadLimit("10000000000000000000"))
        assertEquals(262144L, readDownloadLimit("256"))
        assertEquals(0, readDownloadRetryLimit("64"))
        assertEquals(3, readDownloadRetryLimit("3"))
    }
}
