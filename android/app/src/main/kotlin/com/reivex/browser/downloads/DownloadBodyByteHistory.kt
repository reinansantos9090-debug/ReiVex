package com.reivex.browser.downloads

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val DISPLAY_DAYS = 30
private const val RETAINED_PAST_DAYS = 62L
private const val RETAINED_FUTURE_DAYS = 62L
private const val RETAINED_BUCKETS = (RETAINED_PAST_DAYS + RETAINED_FUTURE_DAYS).toInt()

private fun retainedUtcBuckets(day: Long): LongRange =
    (day - RETAINED_PAST_DAYS + 1L)..(day + RETAINED_FUTURE_DAYS)

private fun Long.plusBytes(other: Long): Long =
    if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other

internal data class DownloadBodyByteTotals(val today: Long, val sevenDays: Long, val thirtyDays: Long)

internal data class DownloadBodyByteSnapshot(
    val days: Map<Long, Long>,
    val fullCoverageFromUtcDay: Long? = null,
)

internal interface DownloadBodyBytePersistence {
    fun read(): DownloadBodyByteSnapshot
    fun write(snapshot: DownloadBodyByteSnapshot)
}

/** Anonymous daily totals. The transfer read path only touches a bounded in-memory buffer. */
internal class DownloadBodyByteHistory(
    private val persistence: DownloadBodyBytePersistence,
    private val wallMillis: () -> Long,
) {
    private val bufferLock = Any()
    private val ioLock = Any()
    private val pending = mutableMapOf<Long, Long>()
    private var bufferedDay: Long? = null
    private var bufferedCoverageFloor: Long? = null
    // Only the I/O lock accesses these. Checkpoint and budget scans share one
    // immutable durable view without doing disk I/O on each admission check.
    private var durable: DownloadBodyByteSnapshot? = null
    private var initialCoverageFrom: Long? = null

    fun record(bytes: Int) {
        if (bytes <= 0) return
        synchronized(bufferLock) {
            val day = downloadUtcDay(wallMillis())
            if (bufferedDay != day) {
                bufferedCoverageFloor = laterDay(bufferedCoverageFloor, pending.trimAround(day))
                bufferedDay = day
            }
            pending[day] = (pending[day] ?: 0).plusBytes(bytes.toLong())
        }
    }

    /** Runs only on the runner's I/O dispatcher, periodically and at shutdown. */
    fun flush() = synchronized(ioLock) {
        val day = downloadUtcDay(wallMillis())
        val saved = load(day)
        val captured = synchronized(bufferLock) {
            DownloadBodyByteSnapshot(pending.toMap(), bufferedCoverageFloor).also {
                pending.clear()
                bufferedCoverageFloor = null
            }
        }
        try {
            val next = combine(saved, captured, day)
            if (next != saved) persist(next)
        } catch (failure: Exception) {
            // Leave the transfer untouched. Merge back so a later checkpoint can retry.
            synchronized(bufferLock) {
                pending.mergeBytes(captured.days)
                bufferedCoverageFloor = laterDay(bufferedCoverageFloor,
                    laterDay(captured.fullCoverageFromUtcDay, pending.trimAround(downloadUtcDay(wallMillis()))))
            }
            throw failure
        }
    }

    /** Includes unflushed chunks; a concurrent flush cannot make them disappear or count twice. */
    fun totals(): DownloadBodyByteTotals = synchronized(ioLock) {
        val day = downloadUtcDay(wallMillis())
        val saved = load(day)
        val retained = combine(saved, DownloadBodyByteSnapshot(emptyMap()), day)
        if (retained.days.size != saved.days.size) {
            // Enforce expiry in the view even if housekeeping cannot write right now.
            try {
                persist(retained)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
        val included = live(retained, day).days
        DownloadBodyByteTotals(
            today = included[day] ?: 0,
            sevenDays = included.sumWindow(day - 6L, day),
            thirtyDays = included.sumWindow(day - DISPLAY_DAYS + 1L, day),
        )
    }

    private var lastBudgetPeriod: DownloadTrafficBudgetPeriod? = null

    /** Actual app-read bytes for the current UTC calendar periods; no disk after initial load. */
    fun budgetUsage(nowMillis: Long = wallMillis()): DownloadTrafficBudgetUsage = synchronized(ioLock) {
        val day = downloadUtcDay(nowMillis)
        val period = lastBudgetPeriod?.takeIf { it.utcDay == day }
            ?: downloadTrafficBudgetPeriod(nowMillis).also { lastBudgetPeriod = it }
        val saved = load(day)
        val retained = retainedUtcBuckets(day)
        val onDisk = saved.days.budgetWindow(period, retained, saved.fullCoverageFromUtcDay ?: initialCoverageFrom)
        val inMemory = synchronized(bufferLock) { pending.budgetWindow(period, retained, bufferedCoverageFloor) }
        val coverageFrom = checkNotNull(laterDay(onDisk.coverageFrom, inMemory.coverageFrom))
        DownloadTrafficBudgetUsage(
            period, onDisk.today.plusBytes(inMemory.today), onDisk.month.plusBytes(inMemory.month),
            day >= coverageFrom, period.firstUtcDayOfMonth >= coverageFrom,
        )
    }

    private fun load(day: Long): DownloadBodyByteSnapshot {
        val saved = durable ?: persistence.read().also { durable = it }
        if (initialCoverageFrom == null) {
            // The v1 snapshot can be missing early days of this month (including
            // the first day on a 31st), or recording may have begun mid-day.
            initialCoverageFrom = saved.fullCoverageFromUtcDay ?: day + 1L
        }
        return saved
    }

    private fun persist(next: DownloadBodyByteSnapshot) {
        persistence.write(next)
        durable = next
    }

    private fun live(saved: DownloadBodyByteSnapshot, day: Long): DownloadBodyByteSnapshot {
        val capture = synchronized(bufferLock) { DownloadBodyByteSnapshot(pending.toMap(), bufferedCoverageFloor) }
        return combine(saved, capture, day)
    }

    private fun combine(saved: DownloadBodyByteSnapshot, capture: DownloadBodyByteSnapshot, day: Long): DownloadBodyByteSnapshot {
        val all = saved.days.toMutableMap().apply { mergeBytes(capture.days) }
        val coverageFrom = laterDay(saved.fullCoverageFromUtcDay ?: initialCoverageFrom,
            laterDay(capture.fullCoverageFromUtcDay, all.trimAround(day)))
        return DownloadBodyByteSnapshot(all, coverageFrom)
    }

    private fun Map<Long, Long>.sumWindow(first: Long, last: Long): Long =
        entries.fold(0L) { sum, (day, bytes) -> if (day in first..last) sum.plusBytes(bytes) else sum }

    private data class BudgetWindow(val today: Long, val month: Long, val coverageFrom: Long?)

    private fun Map<Long, Long>.budgetWindow(
        period: DownloadTrafficBudgetPeriod, retained: LongRange, oldCoverageFrom: Long?,
    ): BudgetWindow {
        var month = 0L
        var coverageFrom = oldCoverageFrom
        for ((bucket, bytes) in this) {
            if (bucket !in retained) coverageFrom = laterDay(coverageFrom, bucket + 1L)
            else if (bucket >= period.firstUtcDayOfMonth && bucket <= period.utcDay) month = month.plusBytes(bytes)
        }
        return BudgetWindow(this[period.utcDay] ?: 0, month, coverageFrom)
    }

    private fun MutableMap<Long, Long>.mergeBytes(other: Map<Long, Long>) {
        other.forEach { (day, bytes) -> this[day] = (this[day] ?: 0).plusBytes(bytes) }
    }

    private fun MutableMap<Long, Long>.trimAround(day: Long): Long? {
        val retained = retainedUtcBuckets(day)
        var coverageFloor: Long? = null
        val iterator = keys.iterator()
        while (iterator.hasNext()) {
            val bucket = iterator.next()
            if (bucket !in retained) {
                coverageFloor = laterDay(coverageFloor, bucket + 1L)
                iterator.remove()
            }
        }
        return coverageFloor
    }
}

private fun laterDay(a: Long?, b: Long?): Long? =
    when { a == null -> b; b == null -> a; else -> maxOf(a, b) }

/** Same-directory rename replaces a complete snapshot. A partial write never overwrites the last total. */
internal class DownloadBodyByteFile(private val file: File) : DownloadBodyBytePersistence {
    override fun read(): DownloadBodyByteSnapshot {
        if (!file.exists()) return DownloadBodyByteSnapshot(emptyMap())
        if (file.length() > MAX_BYTES) throw IOException("Invalid HTTP body byte history")
        val days = linkedMapOf<Long, Long>()
        var fullCoverageFrom: Long? = null
        file.bufferedReader(Charsets.US_ASCII).useLines { lines ->
            lines.forEachIndexed { index, line ->
                if (index == 0 && line.startsWith(VERSION_PREFIX)) {
                    fullCoverageFrom = line.removePrefix(VERSION_PREFIX).toLongOrNull()
                        ?.takeIf { it in UTC_BUCKETS.first..(UTC_BUCKETS.last + 1L) }
                        ?: throw IOException("Invalid HTTP body byte history version or coverage date")
                    return@forEachIndexed
                }
                val limit = if (fullCoverageFrom == null) DISPLAY_DAYS else RETAINED_BUCKETS
                val day = line.substringBefore(':').toLongOrNull()?.takeIf { it in UTC_BUCKETS }
                val bytes = line.substringAfter(':', "").toLongOrNull()
                if (day == null || bytes == null || bytes <= 0 || days.size >= limit ||
                    days.put(day, bytes) != null
                ) throw IOException("Invalid HTTP body byte history")
            }
        }
        return DownloadBodyByteSnapshot(days, fullCoverageFrom)
    }

    override fun write(snapshot: DownloadBodyByteSnapshot) {
        val firstFullDay = checkNotNull(snapshot.fullCoverageFromUtcDay)
        if (snapshot.days.size > RETAINED_BUCKETS ||
            firstFullDay !in UTC_BUCKETS.first..(UTC_BUCKETS.last + 1L) ||
            snapshot.days.any { (day, bytes) -> day !in UTC_BUCKETS || bytes <= 0 }
        ) throw IOException("Invalid HTTP body byte history snapshot")
        val buffer = buildString {
            append(VERSION_PREFIX).append(firstFullDay)
            snapshot.days.toSortedMap().forEach { (day, bytes) -> append('\n').append(day).append(':').append(bytes) }
        }.toByteArray(Charsets.US_ASCII)
        if (buffer.size > MAX_BYTES) {
            throw IOException("HTTP body byte history exceeded its bounded snapshot size")
        }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(buffer)
                output.fd.sync()
            }
            if (!temporary.renameTo(file)) throw IOException("Could not persist HTTP body byte history")
        } finally {
            temporary.delete()
        }
    }

    private companion object {
        const val VERSION_PREFIX = "v2:"
        const val MAX_BYTES = 8192L
        val UTC_BUCKETS = downloadUtcDay(Long.MIN_VALUE)..downloadUtcDay(Long.MAX_VALUE)
    }
}
