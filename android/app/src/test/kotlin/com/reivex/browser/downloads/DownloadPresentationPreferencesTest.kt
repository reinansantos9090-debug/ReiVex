package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadPresentationPreferencesTest {
    @Test fun ageFiltersUseRealCreationTimeAndRejectMissingOrFutureTimestamps() {
        val now = 30L * 24 * 60 * 60 * 1000
        assertTrue(downloadAgeMatches(now - 1_000, DownloadAgeFilter.DAY, now))
        assertFalse(downloadAgeMatches(now - DownloadAgeFilter.DAY.windowMillis - 1, DownloadAgeFilter.DAY, now))
        assertTrue(downloadAgeMatches(0, DownloadAgeFilter.ANY, now))
        assertFalse(downloadAgeMatches(0, DownloadAgeFilter.WEEK, now))
        assertFalse(downloadAgeMatches(now + 1, DownloadAgeFilter.MONTH, now))
    }

    @Test fun progressFormatMigratesUnknownValuesToSafePercentDefault() {
        assertEquals(DownloadProgressDisplay.PERCENT, DownloadProgressDisplay.fromStored(null))
        assertEquals(DownloadProgressDisplay.PERCENT, DownloadProgressDisplay.fromStored("retired"))
        assertEquals(DownloadProgressDisplay.BOTH, DownloadProgressDisplay.fromStored("BOTH"))
    }

    @Test fun bytesToBitsConversionIsDecimalAndClampsNegativeValues() {
        assertEquals("8.0 bit/s", formatBitsPerSecond(1))
        assertEquals("8.0 kbit/s", formatBitsPerSecond(1_000))
        assertEquals("0.0 bit/s", formatBitsPerSecond(-5))
    }
}
