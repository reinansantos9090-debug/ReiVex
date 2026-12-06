package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DownloadTrafficBudgetTest {
    @Test fun dailyBoundaryIsUtcRegardlessOfTheInputOffset() {
        val period = downloadTrafficBudgetPeriod(
            java.time.OffsetDateTime.parse("2026-02-27T21:10:00-03:00").toInstant().toEpochMilli(),
        )
        assertEquals(millis("2026-03-01T00:00:00Z"), period.nextUtcDayAtMillis)
        assertEquals(millis("2026-03-01T00:00:00Z"), period.nextUtcMonthAtMillis)
    }

    @Test fun leapMonthAndYearBoundaries() {
        val leap = downloadTrafficBudgetPeriod(millis("2024-02-28T12:00:00Z"))
        assertEquals(millis("2024-02-29T00:00:00Z"), leap.nextUtcDayAtMillis)
        assertEquals(millis("2024-03-01T00:00:00Z"), leap.nextUtcMonthAtMillis)
        assertEquals(downloadUtcDay(millis("2024-02-01T00:00:00Z")), leap.firstUtcDayOfMonth)
        val year = downloadTrafficBudgetPeriod(millis("2026-12-31T23:59:59.999Z"))
        assertEquals(millis("2027-01-01T00:00:00Z"), year.nextUtcDayAtMillis)
        assertEquals(year.nextUtcDayAtMillis, year.nextUtcMonthAtMillis)
    }

    @Test fun disabledTargetsDoNotBlockAndExactThresholdDoes() {
        val usage = usage()
        val disabled = DownloadTrafficBudgetTargets()
        assertFalse(disabled.enabled)
        assertNull(disabled.resetAt(usage))
        assertTrue(DownloadTrafficBudgetTargets(dayBytes = 5).enabled)
        assertNull(DownloadTrafficBudgetTargets(dayBytes = 6, monthBytes = 11).resetAt(usage))
        assertEquals(usage.period.nextUtcDayAtMillis, DownloadTrafficBudgetTargets(dayBytes = 5).resetAt(usage))
        assertEquals(usage.period.nextUtcMonthAtMillis, DownloadTrafficBudgetTargets(monthBytes = 10).resetAt(usage))
        assertEquals(usage.period.nextUtcMonthAtMillis, DownloadTrafficBudgetTargets(5, 10).resetAt(usage))
        assertTrue(runCatching { DownloadTrafficBudgetTargets(monthBytes = -1) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun aPartialPeriodStillBlocksOnKnownUsageAtOrAboveTheTarget() {
        val usage = usage().copy(hasFullDayCoverage = false, hasFullMonthCoverage = false)
        assertEquals(usage.period.nextUtcDayAtMillis, DownloadTrafficBudgetTargets(dayBytes = 4).resetAt(usage))
        assertEquals(usage.period.nextUtcMonthAtMillis, DownloadTrafficBudgetTargets(monthBytes = 9).resetAt(usage))
    }

    @Test fun representableWallClockExtremesDoNotWrapTheDeadline() {
        val upper = downloadTrafficBudgetPeriod(Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE, upper.nextUtcDayAtMillis)
        assertEquals(Long.MAX_VALUE, upper.nextUtcMonthAtMillis)
        val lower = downloadTrafficBudgetPeriod(Long.MIN_VALUE)
        assertTrue(lower.nextUtcDayAtMillis > Long.MIN_VALUE)
        assertTrue(lower.nextUtcMonthAtMillis >= lower.nextUtcDayAtMillis)
    }

    private fun usage() = DownloadTrafficBudgetUsage(
        downloadTrafficBudgetPeriod(millis("2026-05-10T00:00:00Z")),
        todayBytes = 5,
        monthBytes = 10,
        hasFullDayCoverage = true,
        hasFullMonthCoverage = true,
    )

    private fun millis(iso: String): Long = Instant.parse(iso).toEpochMilli()
}
