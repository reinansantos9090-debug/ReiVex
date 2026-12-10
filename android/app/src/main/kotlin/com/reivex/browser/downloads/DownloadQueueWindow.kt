package com.reivex.browser.downloads

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** Device-local queue window; bits encode Mon..Sun. One-shot deadlines are immutable instants. */
internal data class DownloadQueueWindow(
    val weekdays: Int,
    val start: Int,
    val end: Int,
    val oneShotStart: Long = 0L,
    val oneShotEnd: Long = 0L,
    val strictEnd: Boolean = false,
    val silent: Boolean = false,
    val disableOnComplete: Boolean = false,
    val configuredAt: Long = 0L,
) {
    init {
        require(weekdays in 1..127 && start in 0..1439 && end in 0..1439 && start != end)
        require(oneShotStart == 0L && oneShotEnd == 0L ||
            oneShotStart > 0L && oneShotEnd > oneShotStart && oneShotEnd - oneShotStart <= 2 * DAY_MILLIS)
        require(configuredAt >= 0L && (!disableOnComplete || configuredAt > 0L))
    }

    val isOneShot: Boolean get() = oneShotStart > 0L
    val usesBoundaryAlarm: Boolean get() = configuredAt > 0L

    fun oneShot(now: Long, zone: TimeZone = TimeZone.getDefault()): DownloadQueueWindow {
        val weekly = copy(oneShotStart = 0L, oneShotEnd = 0L)
        val open = if (weekly.allows(now, zone)) weekly.nextClosed(now, zone) else now
        val nextStart = checkNotNull(weekly.nextAllowed(open, zone))
        return weekly.copy(oneShotStart = nextStart, oneShotEnd = weekly.nextClosed(nextStart, zone))
    }

    fun shouldSuspendActive(at: Long, zone: TimeZone = TimeZone.getDefault()): Boolean =
        strictEnd && !allows(at, zone)

    fun silencesNotifications(at: Long, zone: TimeZone = TimeZone.getDefault()): Boolean =
        silent && allows(at, zone)

    fun nextBoundary(at: Long, zone: TimeZone = TimeZone.getDefault()): Long? =
        if (allows(at, zone)) nextClosed(at, zone) else nextAllowed(at, zone)

    /** Match [allows] even if the next DST transition falls before the nominal local end. */
    private fun nextClosed(at: Long, zone: TimeZone): Long {
        if (isOneShot) return oneShotEnd
        var cursor = at
        while (allows(cursor, zone)) {
            val offset = zone.getOffset(cursor)
            val local = cursor + offset
            val midnight = local - Math.floorMod(local, DAY_MILLIS)
            val nominalEnd = midnight + end * MINUTE_MILLIS - offset
            val candidate = if (nominalEnd <= cursor) nominalEnd + DAY_MILLIS else nominalEnd
            cursor = nextOffsetChange(cursor, candidate, zone, offset) ?: candidate
        }
        return cursor
    }

    private fun selected(calendarDay: Int): Boolean = weekdays and (1 shl ((calendarDay + 5) % 7)) != 0

    fun allows(at: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
        if (isOneShot) return at in oneShotStart until oneShotEnd
        val local = Calendar.getInstance(zone).apply { timeInMillis = at }
        val minutes = local.get(Calendar.HOUR_OF_DAY) * 60 + local.get(Calendar.MINUTE)
        val day = local.get(Calendar.DAY_OF_WEEK)
        if (start < end) return selected(day) && minutes in start until end
        val previous = if (day == Calendar.SUNDAY) Calendar.SATURDAY else day - 1
        return (selected(day) && minutes >= start) || (selected(previous) && minutes < end)
    }

    fun nextAllowed(at: Long, zone: TimeZone = TimeZone.getDefault()): Long? {
        if (isOneShot) return when {
            at < oneShotStart -> oneShotStart
            at < oneShotEnd -> at
            else -> null
        }
        val limit = at + 15 * DAY_MILLIS
        var cursor = at
        while (cursor <= limit) {
            if (allows(cursor, zone)) return cursor
            val offset = zone.getOffset(cursor)
            val startAt = nextStartWithOffset(cursor, offset)
            // Search only until the next nominal start. A clock jump before it
            // can open a window at the transition itself, or repeat a start.
            val change = nextOffsetChange(cursor, minOf(startAt, limit), zone, offset)
            if (change == null) return startAt.takeIf { it <= limit && allows(it, zone) }
            cursor = change
        }
        return null
    }

    private fun nextStartWithOffset(at: Long, offset: Int): Long {
        val localMillis = at + offset
        val localMidnight = localMillis - Math.floorMod(localMillis, DAY_MILLIS)
        val weekday = Calendar.getInstance(UTC).apply { timeInMillis = localMidnight }
            .get(Calendar.DAY_OF_WEEK)
        for (daysAhead in 0..7) {
            val day = (weekday - Calendar.SUNDAY + daysAhead) % 7 + Calendar.SUNDAY
            val startAt = localMidnight + daysAhead * DAY_MILLIS + start * MINUTE_MILLIS - offset
            if (startAt >= at && selected(day)) return startAt
        }
        error("A valid weekly window has at least one start in seven days")
    }

    fun summary(): String {
        if (isOneShot) {
            val format = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            return "Uma vez · ${format.format(java.util.Date(oneShotStart))} até ${format.format(java.util.Date(oneShotEnd))}"
        }
        val dayNames = listOf("Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom")
        return dayNames.filterIndexed { i, _ -> weekdays and (1 shl i) != 0 }.joinToString(", ") +
            " · " + formatQueueLocalMinute(start) + "–" + formatQueueLocalMinute(end) +
            if (start > end) " (dia seguinte)" else ""
    }
}

private const val MINUTE_MILLIS = 60_000L
private const val DAY_MILLIS = 24 * 60 * MINUTE_MILLIS
private const val OFFSET_SAMPLE_MILLIS = 6 * 60 * MINUTE_MILLIS
private val UTC = TimeZone.getTimeZone("UTC")

/** Device zone rules have transitions well separated from the sampling interval. */
private fun nextOffsetChange(at: Long, until: Long, zone: TimeZone, offset: Int): Long? {
    var lastUnchanged = at
    while (lastUnchanged < until) {
        val sample = minOf(lastUnchanged + OFFSET_SAMPLE_MILLIS, until)
        if (zone.getOffset(sample) == offset) {
            lastUnchanged = sample
            continue
        }
        var firstChanged = sample
        while (firstChanged - lastUnchanged > 1) {
            val middle = lastUnchanged + (firstChanged - lastUnchanged) / 2
            if (zone.getOffset(middle) == offset) lastUnchanged = middle else firstChanged = middle
        }
        return firstChanged
    }
    return null
}

internal fun formatQueueLocalMinute(value: Int): String =
    String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60)

/** A strict window can preempt network payload, never a verification/publication already beginning. */
internal class DownloadQueueFinalizationGate {
    private val finalizing = hashSetOf<String>()

    @Synchronized
    fun begin(id: String, ensureActive: () -> Unit) {
        ensureActive()
        finalizing.add(id)
    }

    @Synchronized
    fun cancelPayload(id: String, cancel: () -> Unit) {
        if (id !in finalizing) cancel()
    }

    @Synchronized
    fun end(id: String) {
        finalizing.remove(id)
    }
}
