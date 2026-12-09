package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSpeedHistoryStateTest {
    @Test fun acceptsOnlyStrictlyIncreasingMonotonicTimes() {
        val history = TransferSpeedHistoryState()
        assertTrue(history.observe("a", 0, 10, 20, paused = false))
        assertFalse(history.observe("a", 0, 10, 30, paused = false))
        assertFalse(history.observe("a", 0, 9, 40, paused = false))
        assertEquals(listOf(20L), history.snapshot("a", 0).map { it.bytesPerSecond })
        assertTrue(history.observe("a", 0, 11, 0, paused = false))
        assertEquals(0L, history.snapshot("a", 0).last().bytesPerSecond)
    }

    @Test fun evictsByCapacityAndByFixedTimeWindow() {
        val bounded = TransferSpeedHistoryState(capacity = 3, windowMs = 100)
        (0L..4L).forEach { bounded.observe("a", 0, it, it, paused = false) }
        assertEquals(listOf(2L, 3L, 4L), bounded.snapshot("a", 0).map { it.bytesPerSecond })

        bounded.observe("a", 0, 104, 5, paused = false)
        assertEquals(listOf(4L, 5L), bounded.snapshot("a", 0, nowElapsedRealtimeMs = 104)
            .map { it.bytesPerSecond })
    }

    @Test fun changingTransferClearsPreviousSeries() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 0, 1, 100, paused = false)
        history.observe("a", 0, 2, 200, paused = false)
        history.observe("b", 0, 3, 7, paused = false)
        assertTrue(history.snapshot("a", 0).isEmpty())
        assertEquals(listOf(7L), history.snapshot("b", 0).map { it.bytesPerSecond })
    }

    @Test fun changingGenerationStartsAnIndependentSeriesForTheSameTransfer() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 0, 10, 100, paused = false)

        assertTrue(history.snapshot("a", 1).isEmpty())
        assertTrue(history.observe("a", 1, 10, null, paused = false))
        assertNull(summarizeTransferSpeed(history.snapshot("a", 1)))
        history.observe("a", 1, 11, 0, paused = false)

        val current = history.snapshot("a", 1)
        assertEquals(listOf(null, 0L), current.map { it.bytesPerSecond })
        assertEquals(TransferSpeedSummary(1, 0, 0), summarizeTransferSpeed(current))
        assertTrue(history.snapshot("a", 0).isEmpty())
    }

    @Test fun pauseCreatesGapAndResumeStartsWithActualMeasurement() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 0, 1, 80, paused = false)
        history.observe("a", 0, 2, 0, paused = true)
        history.observe("a", 0, 90_000, 64, paused = false)
        assertEquals(listOf(80L, null, 64L), history.snapshot("a", 0).map { it.bytesPerSecond })
    }

    @Test fun unknownIsNotConvertedToZeroAndClearModelsScreenDisposal() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 0, 1, null, paused = false)
        assertNull(history.snapshot("a", 0).single().bytesPerSecond)
        history.observe("a", 0, 2, 0, paused = false)
        assertEquals(listOf(null, 0L), history.snapshot("a", 0).map { it.bytesPerSecond })
        history.clear()
        assertTrue(history.snapshot("a", 0).isEmpty())
        history.observe("a", 0, 3, 8, paused = false)
        assertEquals(listOf(8L), history.snapshot("a", 0).map { it.bytesPerSecond })
    }
}
