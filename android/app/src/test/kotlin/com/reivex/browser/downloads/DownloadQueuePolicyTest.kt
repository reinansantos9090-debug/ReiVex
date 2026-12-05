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

    @Test fun optInPacerKeepsOneClockPerFileAndUsesOnlyTheStricterDelay() {
        var ms = 100L
        val clock = { ms }
        val global = DownloadGlobalLimiter(clock)
        assertSame(global, downloadPacer(global, 0, clock))
        global.setLimit(1024L * 1024L)
        val first = downloadPacer(global, 256, clock) as DownloadCombinedPacer
        val second = downloadPacer(global, 512, clock) as DownloadCombinedPacer
        assertEquals(64 * 1024, first.readSize(256 * 1024))
        val firstChunk = first.reserve(65536)
        val secondChunk = second.reserve(65536)
        assertEquals(250L, first.remaining(firstChunk))
        assertEquals(126L, second.remaining(secondChunk))
        assertEquals(500L, first.remaining(first.reserve(65536)))
        ms = 200L
        global.setLimit(0)
        assertEquals(150L, first.remaining(firstChunk))
        assertEquals(25L, second.remaining(secondChunk))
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

    @Test fun backgroundCapIsOptInAndNeverReplacesTheConfiguredGlobalLimit() {
        val cap = readBackgroundDownloadLimit("512")
        assertEquals(512L * 1024, cap)
        assertEquals(0L, readBackgroundDownloadLimit("0"))
        assertEquals(0L, readBackgroundDownloadLimit("99999999999999999999"))
        assertEquals(0L, effectiveDownloadLimit(0, cap, false, false))
        assertEquals(0L, effectiveDownloadLimit(0, cap, true, true))
        assertEquals(cap, effectiveDownloadLimit(0, cap, true, false))
        assertEquals(256L * 1024, effectiveDownloadLimit(256L * 1024, cap, true, false))
        assertEquals(256L * 1024, effectiveDownloadLimit(256L * 1024, cap, true, true))
    }
}
