package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSpeedHistoryStateTest {
    @Test fun acceptsOnlyStrictlyIncreasingMonotonicTimes() {
        val history = TransferSpeedHistoryState()
        assertTrue(history.observe("a", 10, 20, paused = false))
        assertFalse(history.observe("a", 10, 30, paused = false))
        assertFalse(history.observe("a", 9, 40, paused = false))
        assertEquals(listOf(20L), history.snapshot().map { it.bytesPerSecond })
        assertTrue(history.observe("a", 11, 0, paused = false))
        assertEquals(0L, history.snapshot().last().bytesPerSecond)
    }

    @Test fun evictsByCapacityAndByFixedTimeWindow() {
        val bounded = TransferSpeedHistoryState(capacity = 3, windowMs = 100)
        (0L..4L).forEach { bounded.observe("a", it, it, paused = false) }
        assertEquals(listOf(2L, 3L, 4L), bounded.snapshot().map { it.bytesPerSecond })

        bounded.observe("a", 104, 5, paused = false)
        assertEquals(listOf(4L, 5L), bounded.snapshot(nowElapsedRealtimeMs = 104)
            .map { it.bytesPerSecond })
    }

    @Test fun changingTransferClearsPreviousSeries() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 1, 100, paused = false)
        history.observe("a", 2, 200, paused = false)
        history.observe("b", 3, 7, paused = false)
        assertEquals("b", history.transferId)
        assertEquals(listOf(7L), history.snapshot().map { it.bytesPerSecond })
    }

    @Test fun pauseCreatesGapAndResumeStartsWithActualMeasurement() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 1, 80, paused = false)
        history.observe("a", 2, 0, paused = true)
        history.observe("a", 90_000, 64, paused = false)
        assertEquals(listOf(80L, null, 64L), history.snapshot().map { it.bytesPerSecond })
    }

    @Test fun unknownIsNotConvertedToZeroAndClearModelsScreenDisposal() {
        val history = TransferSpeedHistoryState()
        history.observe("a", 1, null, paused = false)
        assertNull(history.snapshot().single().bytesPerSecond)
        history.observe("a", 2, 0, paused = false)
        assertEquals(listOf(null, 0L), history.snapshot().map { it.bytesPerSecond })
        history.clear()
        assertNull(history.transferId)
        assertTrue(history.snapshot().isEmpty())
    }
}
