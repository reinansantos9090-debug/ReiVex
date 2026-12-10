package com.reivex.browser.downloads

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class DownloadHistoryDatesTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val east = TimeZone.getTimeZone("America/New_York")

    @Test fun todayAndYesterdayUseLocalCivilMidnightAndExcludeNextBoundary() {
        val now = time(east, 2026, 12, 9, 3)
        val today = range(DownloadAgeFilter.TODAY, now, east)
        val yesterday = range(DownloadAgeFilter.YESTERDAY, now, east)
        assertEquals(time(east, 2026, 12, 9), today.from)
        assertEquals(time(east, 2026, 12, 10), today.until)
        assertEquals(time(east, 2026, 12, 8), yesterday.from)
        assertEquals(today.from, yesterday.until)
        assertFalse(yesterday.matches(today.from))
        assertTrue(today.matches(today.from))
        assertFalse(today.matches(today.until))
    }

    @Test fun dstShortAndLongCalendarDaysAreNotAssumedToBe24Hours() {
        val spring = range(DownloadAgeFilter.TODAY, time(east, 2026, 3, 8, 12), east)
        val autumn = range(DownloadAgeFilter.TODAY, time(east, 2026, 11, 1, 12), east)
        assertEquals(23 * 3_600_000L, spring.until - spring.from)
        assertEquals(25 * 3_600_000L, autumn.until - autumn.from)

        // Historically DST started at midnight in this zone. The start of
        // that civil day was 01:00, but the following day began at 00:00 again.
        val saoPaulo = TimeZone.getTimeZone("America/Sao_Paulo")
        val jump = range(DownloadAgeFilter.TODAY, time(saoPaulo, 2018, 11, 4, 12), saoPaulo)
        assertEquals(time(saoPaulo, 2018, 11, 4, 1), jump.from)
        assertEquals(time(saoPaulo, 2018, 11, 5), jump.until)

        val havana = TimeZone.getTimeZone("America/Havana")
        val fold = range(DownloadAgeFilter.TODAY, time(havana, 2018, 11, 4, 12), havana)
        assertEquals(25 * 3_600_000L, fold.until - fold.from)
    }

    @Test fun localeWeekAndCalendarMonthYearIncludeTheirCorrectBoundaries() {
        val now = time(utc, 2026, 12, 9)
        val us = range(DownloadAgeFilter.THIS_WEEK, now, utc, Locale.US)
        val france = range(DownloadAgeFilter.THIS_WEEK, now, utc, Locale.FRANCE)
        assertEquals(time(utc, 2026, 12, 6), us.from)
        assertEquals(time(utc, 2026, 12, 13), us.until)
        assertEquals(time(utc, 2026, 12, 7), france.from)
        assertEquals(time(utc, 2026, 12, 14), france.until)
        val month = range(DownloadAgeFilter.THIS_MONTH, now, utc)
        val year = range(DownloadAgeFilter.THIS_YEAR, now, utc)
        assertEquals(time(utc, 2026, 12, 1), month.from)
        assertEquals(time(utc, 2026, 1, 1), year.from)
        assertEquals(time(utc, 2027, 1, 1), month.until)
        assertEquals(month.until, year.until)
    }

    @Test fun customDatesValidateAndIncludeBothDaysAcrossMonthChange() {
        assertNull(DownloadHistoryDay.parse("29/02/2026"))
        assertEquals("29/02/2024", DownloadHistoryDay.parse("29/02/2024")?.label())
        assertNull(DownloadHistoryDay.unpack(20260431))
        val from = checkNotNull(DownloadHistoryDay.parse("31/01/2026"))
        val to = checkNotNull(DownloadHistoryDay.parse("01/02/2026"))
        val now = time(east, 2026, 2, 2)
        val period = requireNotNull(downloadHistoryRange(DownloadAgeFilter.CUSTOM, now, east, Locale.US, from, to))
        assertEquals(time(east, 2026, 1, 31), period.from)
        assertTrue(period.matches(time(east, 2026, 2, 2) - 1))
        assertFalse(period.matches(time(east, 2026, 2, 2)))
        assertNull(downloadHistoryRange(DownloadAgeFilter.CUSTOM, now, east, Locale.US, to, from))
    }

    @Test fun usesCompletionForCalendarHistoryButKeepsLegacyAndRollingDates() {
        assertEquals(12L, downloadHistoryDate(DownloadAgeFilter.TODAY, true, 12L, 3L))
        assertEquals(3L, downloadHistoryDate(DownloadAgeFilter.TODAY, true, null, 3L))
        assertEquals(3L, downloadHistoryDate(DownloadAgeFilter.TODAY, false, 12L, 3L))
        assertEquals(3L, downloadHistoryDate(DownloadAgeFilter.WEEK, true, 12L, 3L))
    }

    private fun range(filter: DownloadAgeFilter, now: Long, zone: TimeZone, locale: Locale = Locale.US) =
        requireNotNull(downloadHistoryRange(filter, now, zone, locale))

    private fun time(z: TimeZone, y: Int, m: Int, d: Int, h: Int = 0): Long =
        GregorianCalendar(z).apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis
}
