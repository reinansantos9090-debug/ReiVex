package com.reivex.browser.downloads

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private const val UTC_DAY_MILLIS = 86_400_000L
internal const val DOWNLOAD_BODY_HISTORY_DAYS = 30

private fun utcDay(wallMillis: Long): Long = Math.floorDiv(wallMillis, UTC_DAY_MILLIS)
private fun Long.plusBytes(other: Long): Long =
    if (this > Long.MAX_VALUE - other) Long.MAX_VALUE else this + other

internal data class DownloadBodyByteTotals(val today: Long, val sevenDays: Long, val thirtyDays: Long)

internal interface DownloadBodyBytePersistence {
    fun read(): Map<Long, Long>
    fun write(days: Map<Long, Long>)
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

    fun record(bytes: Int) {
        if (bytes <= 0) return
        synchronized(bufferLock) {
            val day = utcDay(wallMillis())
            if (bufferedDay != day) {
                pending.keepRecent(day)
                bufferedDay = day
            }
            pending[day] = (pending[day] ?: 0).plusBytes(bytes.toLong())
        }
    }

    /** Runs only on the runner's I/O dispatcher, periodically and at shutdown. */
    fun flush() = synchronized(ioLock) {
        val (now, captured) = synchronized(bufferLock) {
            val day = utcDay(wallMillis())
            pending.keepRecent(day)
            if (pending.isEmpty()) return
            day to pending.toMap().also { pending.clear() }
        }
        try {
            val durable = persistence.read().toMutableMap()
            durable.mergeBytes(captured)
            durable.keepRecent(now)
            persistence.write(durable)
        } catch (failure: Exception) {
            // Leave the transfer untouched. Merge back so a later checkpoint can retry.
            synchronized(bufferLock) {
                pending.mergeBytes(captured)
                pending.keepRecent(utcDay(wallMillis()))
            }
            throw failure
        }
    }

    /** Includes unflushed chunks; a concurrent flush cannot make them disappear or count twice. */
    fun totals(): DownloadBodyByteTotals = synchronized(ioLock) {
        val day = utcDay(wallMillis())
        val stored = persistence.read()
        val included = stored.toMutableMap().apply { keepRecent(day) }
        if (included.size != stored.size) {
            // Enforce expiry in the view even if housekeeping cannot write right now.
            try {
                persistence.write(included)
            } catch (_: IOException) {
            } catch (_: SecurityException) {
            }
        }
        synchronized(bufferLock) { included.mergeBytes(pending) }
        included.keepRecent(day)
        DownloadBodyByteTotals(
            today = included[day] ?: 0,
            sevenDays = included.entries.filter { it.key >= day - 6 }.fold(0L) { sum, entry -> sum.plusBytes(entry.value) },
            thirtyDays = included.values.fold(0L) { sum, bytes -> sum.plusBytes(bytes) },
        )
    }

    private fun MutableMap<Long, Long>.keepRecent(day: Long) {
        keys.retainAll { it in (day - DOWNLOAD_BODY_HISTORY_DAYS + 1)..day }
    }

    private fun MutableMap<Long, Long>.mergeBytes(other: Map<Long, Long>) {
        other.forEach { (day, bytes) -> this[day] = (this[day] ?: 0).plusBytes(bytes) }
    }
}

/** Same-directory rename replaces a complete snapshot. A partial write never overwrites the last total. */
internal class DownloadBodyByteFile(private val file: File) : DownloadBodyBytePersistence {
    override fun read(): Map<Long, Long> {
        if (!file.exists()) return emptyMap()
        if (file.length() > MAX_BYTES) throw IOException("Invalid HTTP body byte history")
        val days = linkedMapOf<Long, Long>()
        file.bufferedReader(Charsets.US_ASCII).useLines { lines ->
            lines.forEach { line ->
                val day = line.substringBefore(':').toLongOrNull()
                val bytes = line.substringAfter(':', "").toLongOrNull()
                if (day == null || bytes == null || bytes <= 0 || days.size >= DOWNLOAD_BODY_HISTORY_DAYS ||
                    days.put(day, bytes) != null
                ) throw IOException("Invalid HTTP body byte history")
            }
        }
        return days
    }

    override fun write(days: Map<Long, Long>) {
        val buffer = days.toSortedMap().entries.joinToString("\n") { (day, bytes) -> "$day:$bytes" }
            .toByteArray(Charsets.US_ASCII)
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
        const val MAX_BYTES = 2048L
    }
}
