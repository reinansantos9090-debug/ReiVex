package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferSpeedSummaryTest {
    @Test fun realZeroCountsButPauseAndUnknownDoNot() {
        val points = listOf(10_000L, null, 0L, 5_000L).mapIndexed { i, rate ->
            TransferSpeedPoint(i.toLong(), rate)
        }
        assertEquals(TransferSpeedSummary(3, 5_000L, 10_000L), summarizeTransferSpeed(points))
    }

    @Test fun noMeasurementsHasNoNumericSummary() {
        assertNull(summarizeTransferSpeed(emptyList()))
        assertNull(summarizeTransferSpeed(listOf(TransferSpeedPoint(1, null), TransferSpeedPoint(2, -1))))
    }

    @Test fun extremeRatesDoNotOverflow() {
        val points = listOf(TransferSpeedPoint(1, Long.MAX_VALUE), TransferSpeedPoint(2, Long.MAX_VALUE))
        assertEquals(TransferSpeedSummary(2, Long.MAX_VALUE, Long.MAX_VALUE), summarizeTransferSpeed(points))
    }
}
