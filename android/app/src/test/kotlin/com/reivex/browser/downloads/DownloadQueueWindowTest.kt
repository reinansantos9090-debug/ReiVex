package com.reivex.browser.downloads

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class DownloadQueueWindowTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: TimeZone = utc): Long =
        Calendar.getInstance(zone).apply {
            clear(); set(year, month - 1, day, hour, minute)
        }.timeInMillis

    @Test fun sameDayWindowUsesSelectedWeekdaysAndExclusiveEnd() {
        // Dec 7, 2026 is Monday.
        val window = DownloadQueueWindow(1, 8 * 60, 13 * 60)
        assertFalse(window.allows(at(2026, 12, 7, 7, 59), utc))
        assertTrue(window.allows(at(2026, 12, 7, 8, 0), utc))
        assertFalse(window.allows(at(2026, 12, 7, 13, 0), utc))
        assertEquals(at(2026, 12, 14, 8, 0), window.nextAllowed(at(2026, 12, 7, 13, 5), utc))
    }

    @Test fun overnightWindowExtendsOnlyFromASelectedDay() {
        val friday = 1 shl 4
        val window = DownloadQueueWindow(friday, 22 * 60, 2 * 60)
        assertFalse(window.allows(at(2026, 12, 11, 1, 59), utc))
        assertTrue(window.allows(at(2026, 12, 11, 22, 0), utc))
        assertTrue(window.allows(at(2026, 12, 12, 1, 59), utc))
        assertFalse(window.allows(at(2026, 12, 12, 2, 0), utc))
        assertEquals(at(2026, 12, 18, 22, 0), window.nextAllowed(at(2026, 12, 12, 2, 0), utc))
    }

    @Test fun springGapDoesNotStartOutsideTheWindow() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val sunday = 1 shl 6
        val window = DownloadQueueWindow(sunday, 2 * 60 + 15, 3 * 60)
        assertEquals(at(2026, 3, 15, 2, 15, zone),
            window.nextAllowed(at(2026, 3, 8, 1, 59, zone), zone))
    }
}
