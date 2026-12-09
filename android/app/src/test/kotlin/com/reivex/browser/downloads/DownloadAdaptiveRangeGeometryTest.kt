package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadAdaptiveRangeGeometryTest {
    private val mib = 1024L * 1024
    private val total = 32 * mib

    @Test fun hostCapReducesRangeRequestsWhilePreservingExactCoverageAndWaveEnvelope() {
        val baseline = verifiedWaves(32)
        val planned = plannedAdaptiveRangeWorkers(32, 2, true, 0, true)
        val capped = verifiedWaves(planned)

        assertEquals(2, planned)
        assertEquals(64, baseline.sumOf { it.size })
        assertEquals(8, capped.sumOf { it.size })
        assertTrue(capped.all { wave -> wave.size == 2 && wave.all { it.last - it.first + 1 == 4 * mib } })
    }

    @Test fun disabledManualPacedAndAbsentCapsPreserveExistingGeometry() {
        val baseline = verifiedWaves(32)
        assertEquals(baseline, verifiedWaves(plannedAdaptiveRangeWorkers(32, 2, false, 0, true)))
        for (override in downloadConnectionChoices) {
            assertEquals(baseline, verifiedWaves(plannedAdaptiveRangeWorkers(32, 2, true, override, true)))
        }
        assertEquals(verifiedWaves(32, rateLimited = true),
            verifiedWaves(plannedAdaptiveRangeWorkers(32, 2, true, 0, false), rateLimited = true))
        assertEquals(baseline, verifiedWaves(plannedAdaptiveRangeWorkers(32, 2, true, 0, false)))
        for (cap in listOf(-1, 0, 1, 33)) {
            assertEquals(baseline, verifiedWaves(plannedAdaptiveRangeWorkers(32, cap, true, 0, true)))
        }
    }

    @Test fun hostCeilingNeverRaisesExistingEffectiveWorkerCount() {
        assertEquals(4, plannedAdaptiveRangeWorkers(4, 8, true, 0, true))
        assertEquals(4, plannedAdaptiveRangeWorkers(4, 4, true, 0, true))
        assertEquals(1, plannedAdaptiveRangeWorkers(1, 2, true, 0, true))
        assertEquals(31, plannedAdaptiveRangeWorkers(32, 31, true, 0, true))
        assertEquals(2, plannedAdaptiveRangeWorkers(32, 2, true, 3, true))
    }

    private fun verifiedWaves(workers: Int, rateLimited: Boolean = false): List<List<LongRange>> {
        val waves = mutableListOf<List<LongRange>>()
        var offset = 0L
        while (offset < total) {
            val ranges = downloadSegmentWave(offset, total, workers, "4", rateLimited = rateLimited)
            assertTrue(ranges.isNotEmpty())
            assertTrue(ranges.size <= workers)
            assertTrue(ranges.sumOf { it.last - it.first + 1 } <= 16 * mib)
            for (range in ranges) {
                assertEquals(offset, range.first)
                assertTrue(range.last in offset until total)
                offset = range.last + 1
            }
            waves += ranges
        }
        assertEquals(total, offset)
        return waves
    }
}
