package com.reivex.browser.downloads

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** Kept as civil dates in the picker so timezone changes never move a selected date. */
internal data class DownloadHistoryDay(val year: Int, val month: Int, val day: Int) {
    val packed: Int get() = year * 10_000 + month * 100 + day

    fun plusDays(days: Int): DownloadHistoryDay = GregorianCalendar(UTC).apply {
        clear()
        set(year, month - 1, day)
        add(Calendar.DATE, days)
    }.let(::downloadCalendarDay)

    /** Build each boundary independently: a DST jump at midnight may start a day at 01:00. */
    fun startsAt(zone: TimeZone): Long {
        val candidate = GregorianCalendar(zone).apply { clear(); set(year, month - 1, day) }.timeInMillis
        // In zones whose clock repeats midnight, Calendar chooses the later
        // offset. Recover the earlier matching midnight when there is one.
        val previousOffset = zone.getOffset(candidate - 86_400_000L)
        val offsetShift = previousOffset - zone.getOffset(candidate)
        val earlier = candidate - offsetShift
        return if (offsetShift > 0 && zone.getOffset(earlier) == previousOffset &&
            downloadHistoryDayAt(earlier, zone) == this) earlier else candidate
    }

    fun label(): String = "%02d/%02d/%04d".format(Locale.ROOT, day, month, year)

    companion object {
        private val civilPattern = Regex("""([0-9]{2})/([0-9]{2})/([0-9]{4})""")
        fun unpack(value: Int): DownloadHistoryDay? =
            valid(value / 10_000, value / 100 % 100, value % 100)

        fun parse(text: String): DownloadHistoryDay? =
            civilPattern.matchEntire(text.trim())?.groupValues?.let { parts ->
                valid(parts[3].toInt(), parts[2].toInt(), parts[1].toInt())
            }

        private fun valid(year: Int, month: Int, day: Int): DownloadHistoryDay? {
            if (year !in 1970..9999 || month !in 1..12 || day !in 1..31) return null
            return runCatching {
                GregorianCalendar(UTC).apply {
                    isLenient = false
                    clear()
                    set(year, month - 1, day)
                }.timeInMillis
                DownloadHistoryDay(year, month, day)
            }.getOrNull()
        }
    }
}

private val UTC = TimeZone.getTimeZone("UTC")

private fun downloadCalendarDay(calendar: Calendar) = DownloadHistoryDay(
    calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH),
)

internal fun downloadHistoryDayAt(time: Long, zone: TimeZone): DownloadHistoryDay =
    GregorianCalendar(zone).apply { timeInMillis = time }.let(::downloadCalendarDay)

internal data class DownloadHistoryDateBounds(val from: Long, val until: Long) {
    fun matches(time: Long): Boolean = time > 0 && time >= from && time < until
}

internal fun downloadHistoryRange(
    filter: DownloadAgeFilter,
    now: Long,
    zone: TimeZone,
    locale: Locale,
    customFrom: DownloadHistoryDay? = null,
    customTo: DownloadHistoryDay? = null,
): DownloadHistoryDateBounds? {
    val calendar = GregorianCalendar(zone, locale).apply { timeInMillis = now }
    val today = downloadCalendarDay(calendar)
    val (from, until) = when (filter) {
        DownloadAgeFilter.TODAY -> today to today.plusDays(1)
        DownloadAgeFilter.YESTERDAY -> today.plusDays(-1) to today
        DownloadAgeFilter.THIS_WEEK -> {
            val elapsed = (calendar.get(Calendar.DAY_OF_WEEK) - calendar.firstDayOfWeek + 7) % 7
            today.plusDays(-elapsed) to today.plusDays(7 - elapsed)
        }
        DownloadAgeFilter.THIS_MONTH -> {
            val next = if (today.month == 12) DownloadHistoryDay(today.year + 1, 1, 1)
                else DownloadHistoryDay(today.year, today.month + 1, 1)
            today.copy(day = 1) to next
        }
        DownloadAgeFilter.THIS_YEAR -> DownloadHistoryDay(today.year, 1, 1) to
            DownloadHistoryDay(today.year + 1, 1, 1)
        DownloadAgeFilter.CUSTOM -> {
            if (customFrom == null || customTo == null || customFrom.packed > customTo.packed) return null
            customFrom to customTo.plusDays(1)
        }
        else -> return null
    }
    return DownloadHistoryDateBounds(from.startsAt(zone), until.startsAt(zone))
}

/** Calendar history refers to completion; legacy records still have their creation date as a fallback. */
internal fun downloadHistoryDate(
    filter: DownloadAgeFilter, completed: Boolean, completedAt: Long?, createdAt: Long,
): Long = if (filter.isCalendar && completed) completedAt?.takeIf { it > 0 } ?: createdAt else createdAt
