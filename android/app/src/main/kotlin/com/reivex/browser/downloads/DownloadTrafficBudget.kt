package com.reivex.browser.downloads

import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.TimeZone

internal const val DOWNLOAD_UTC_DAY_MILLIS = 86_400_000L

internal fun downloadUtcDay(wallMillis: Long): Long = Math.floorDiv(wallMillis, DOWNLOAD_UTC_DAY_MILLIS)

private fun utcMidnightMillis(day: Long): Long = when {
    day > Long.MAX_VALUE / DOWNLOAD_UTC_DAY_MILLIS -> Long.MAX_VALUE
    day < Long.MIN_VALUE / DOWNLOAD_UTC_DAY_MILLIS -> Long.MIN_VALUE
    else -> day * DOWNLOAD_UTC_DAY_MILLIS
}

internal data class DownloadTrafficBudgetPeriod(
    val utcDay: Long,
    val firstUtcDayOfMonth: Long,
    val nextUtcDayAtMillis: Long,
    val nextUtcMonthAtMillis: Long,
)

internal fun downloadTrafficBudgetPeriod(wallMillis: Long): DownloadTrafficBudgetPeriod {
    // Use the same UTC buckets as the body meter; never depend on local time or DST.
    val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
        gregorianChange = Date(Long.MIN_VALUE)
        timeInMillis = wallMillis
    }
    val day = downloadUtcDay(wallMillis)
    val first = day - calendar.get(Calendar.DAY_OF_MONTH) + 1L
    return DownloadTrafficBudgetPeriod(
        day, first, utcMidnightMillis(day + 1L),
        utcMidnightMillis(first + calendar.getActualMaximum(Calendar.DAY_OF_MONTH)),
    )
}

internal data class DownloadTrafficBudgetUsage(
    val period: DownloadTrafficBudgetPeriod,
    val todayBytes: Long,
    val monthBytes: Long,
    // Coverage of calendar history after initial recording/migration, not a guarantee
    // against lost writes, process termination or an incorrect device clock.
    val hasFullDayCoverage: Boolean,
    val hasFullMonthCoverage: Boolean,
)

/** Admission targets, not bandwidth limits. A transfer already admitted can finish. */
internal data class DownloadTrafficBudgetTargets(val dayBytes: Long = 0L, val monthBytes: Long = 0L) {
    init {
        require(dayBytes >= 0L && monthBytes >= 0L)
    }

    val enabled: Boolean get() = dayBytes > 0L || monthBytes > 0L

    /**
     * New covered transfers can start again only after every reached target resets.
     * Partial history is a lower bound, so reaching the target still counts.
     */
    fun resetAt(usage: DownloadTrafficBudgetUsage): Long? {
        val daily = dayBytes > 0L && usage.todayBytes >= dayBytes
        val monthly = monthBytes > 0L && usage.monthBytes >= monthBytes
        return when {
            monthly -> usage.period.nextUtcMonthAtMillis
            daily -> usage.period.nextUtcDayAtMillis
            else -> null
        }
    }
}
