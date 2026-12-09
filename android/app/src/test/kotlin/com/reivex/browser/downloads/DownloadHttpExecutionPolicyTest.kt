package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadHttpExecutionPolicyTest {
    private val mib = 1024L * 1024

    @Test fun preferenceMigrationKeepsExistingMode() {
        assertEquals(DownloadHttpExecution.EXISTING, DownloadHttpExecution.from(null))
        assertEquals(DownloadHttpExecution.EXISTING, DownloadHttpExecution.from("invalid"))
        assertEquals(DownloadHttpExecution.SMART, DownloadHttpExecution.from("SMART"))
    }

    @Test fun turboRollsBackUnproductiveExtraWorkers() {
        val settings = DownloadTurboTuning(16, "1", metered = false)
        assertEquals(4, settings.current.workers)
        repeat(2) { settings.record(8 * mib, 400, 64 * mib) }
        assertEquals(6, settings.current.workers)
        repeat(2) { settings.record(8 * mib, 440, 64 * mib) }
        assertEquals(4, settings.current.workers)
    }

    @Test fun turboKeepsGainsButNeverPassesCeiling() {
        val settings = DownloadTurboTuning(3, "4", metered = true)
        assertEquals(2, settings.current.workers)
        repeat(2) { settings.record(4 * mib, 400, 64 * mib) }
        assertEquals(3, settings.current.workers)
        repeat(2) { settings.record(6 * mib, 400, 64 * mib) }
        repeat(10) { settings.record(6 * mib, 400, 64 * mib) }
        assertEquals(HttpRangeTuning(3, "4"), settings.current)
        repeat(2) { settings.record(2 * mib, 1000, 64 * mib) }
        assertEquals(1, settings.current.workers)
    }

    @Test fun tinyTailAndVeryFastLoopbackAreNotUsedAsBandwidthSamples() {
        val settings = DownloadTurboTuning(16, "1", metered = false)
        repeat(12) {
            settings.record(2 * mib, 500, 2 * mib)
            settings.record(8 * mib, 2, 64 * mib)
        }
        assertEquals(HttpRangeTuning(4, "1"), settings.current)
    }
}
