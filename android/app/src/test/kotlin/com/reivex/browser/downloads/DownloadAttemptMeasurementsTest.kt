package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadAttemptMeasurementsTest {
    @Test fun startsFromResumedBytesAndDoesNotIncludePublicationSizeChanges() {
        var clock = 0L
        val measurements = DownloadAttemptMeasurements { clock }
        val token = measurements.begin("a", 2L, 4_000L)
        clock = 500L
        assertNull(measurements.read("a", 2L, 4_400L, isRunning = true)?.averageBytesPerSecond)
        clock = 2_000L
        assertEquals(800L, measurements.read("a", 2L, 5_600L, isRunning = true)?.averageBytesPerSecond)
        measurements.finish(token)
        clock += 8_000L
        assertEquals(DownloadRateReading(2_000L, 800L), measurements.read("a", 2L, 9_000L, isRunning = false))
    }

    @Test fun restartResetsBaselineAndOldOwnerCannotFinishNewAttempt() {
        var clock = 10_000L
        val measurements = DownloadAttemptMeasurements { clock }
        val old = measurements.begin("a", 1L, 50_000L)
        val new = measurements.begin("a", 1L, 12_000L)
        clock += 3_000L
        measurements.finish(old)
        assertNull(measurements.read("a", 2L, 30_000L, isRunning = true))
        assertEquals(DownloadRateReading(3_000L, 100L), measurements.read("a", 1L, 12_300L, isRunning = true))
        clock += 1_000L
        assertEquals(DownloadRateReading(0, null), measurements.read("a", 1L, 0L, isRunning = true))
        clock += 1_000L
        assertEquals(DownloadRateReading(1_000L, 150L), measurements.read("a", 1L, 150L, isRunning = true))
        measurements.finish(new)
    }

    @Test fun defaultAndUnobserved() {
        assertEquals(DownloadSpeedDisplay.CURRENT, DownloadSpeedDisplay.fromStored(null))
        assertEquals(DownloadSpeedDisplay.CURRENT, DownloadSpeedDisplay.fromStored("malformed"))
        assertEquals(DownloadSpeedDisplay.AVERAGE, DownloadSpeedDisplay.fromStored("AVERAGE"))
        assertNull(DownloadAttemptMeasurements { 0L }.read("saved", 1L, 50_000L, isRunning = false))
    }
}
