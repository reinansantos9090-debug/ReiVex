package com.reivex.browser.downloads

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Recurring device-local window for starting downloads; bits encode Mon..Sun. */
internal data class DownloadQueueWindow(val weekdays: Int, val start: Int, val end: Int) {
    init { require(weekdays in 1..127 && start in 0..1439 && end in 0..1439 && start != end) }

    private fun selected(calendarDay: Int): Boolean = weekdays and (1 shl ((calendarDay + 5) % 7)) != 0

    fun allows(at: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
        val local = Calendar.getInstance(zone).apply { timeInMillis = at }
        val minutes = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE)
        val day = local.get(Calendar.DAY_OF_WEEK)
        if (start < end) return selected(day) && minutes in start until end
        val previous = if (day == Calendar.SUNDAY) Calendar.SATURDAY else day - 1
        return (selected(day) && minutes >= start) || (selected(previous) && minutes < end)
    }

    fun nextAllowed(at: Long, zone: TimeZone = TimeZone.getDefault()): Long? {
        if (allows(at, zone)) return at
        val day = Calendar.getInstance(zone).apply {
            timeInMillis = at
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // A spring-forward can skip the requested wall time. Use the normalized
        // time only if it is still inside the configured window; otherwise skip.
        repeat(15) {
            if (selected(day.get(Calendar.DAY_OF_WEEK))) {
                val startAt = (day.clone() as Calendar).apply {
                    set(Calendar.HOUR_OF_DAY, start / 60)
                    set(Calendar.MINUTE, start % 60)
                }.timeInMillis
                if (startAt >= at && allows(startAt, zone)) return startAt
            }
            day.add(Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    fun summary(): String {
        val dayNames = listOf("Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom")
        return dayNames.filterIndexed { i, _ -> weekdays and (1 shl i) != 0 }.joinToString(", ") +
            " · " + formatQueueLocalMinute(start) + "–" + formatQueueLocalMinute(end) +
            if (start > end) " (dia seguinte)" else ""
    }
}

internal fun formatQueueLocalMinute(value: Int): String =
    String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60)
