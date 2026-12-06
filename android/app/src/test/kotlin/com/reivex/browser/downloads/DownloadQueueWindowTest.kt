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

    @Test fun springGapStartsAtTheFirstRealMinuteWithinTheWindow() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val window = DownloadQueueWindow(1 shl 6, 2 * 60 + 30, 3 * 60 + 15)
        assertEquals(at(2026, 3, 8, 7, 0),
            window.nextAllowed(at(2026, 3, 8, 6, 59), zone))
    }

    @Test fun fallFoldUsesTheFirstStartThenCanUseTheRepeatedStart() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val window = DownloadQueueWindow(1 shl 6, 75, 105)
        assertEquals(at(2026, 11, 1, 5, 15),
            window.nextAllowed(at(2026, 11, 1, 4, 59), zone))
        assertEquals(at(2026, 11, 1, 5, 30),
            window.nextAllowed(at(2026, 11, 1, 5, 30), zone))
        assertEquals(at(2026, 11, 1, 6, 15),
            window.nextAllowed(at(2026, 11, 1, 5, 45), zone))
    }

    @Test fun backwardJumpCanReopenAnOvernightWindowAtTheTransition() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val window = DownloadQueueWindow(1 shl 5, 22 * 60, 90)
        assertFalse(window.allows(at(2026, 11, 1, 5, 30), zone))
        assertEquals(at(2026, 11, 1, 6, 0),
            window.nextAllowed(at(2026, 11, 1, 5, 30), zone))
        assertFalse(window.allows(at(2026, 11, 1, 6, 30), zone))
    }

    @Test fun handlesNonHourOffsetChanges() {
        val zone = TimeZone.getTimeZone("Australia/Lord_Howe")
        val window = DownloadQueueWindow(1 shl 6, 2 * 60 + 15, 2 * 60 + 40)
        assertEquals(at(2026, 10, 3, 15, 30),
            window.nextAllowed(at(2026, 10, 3, 15, 29), zone))
    }
}
