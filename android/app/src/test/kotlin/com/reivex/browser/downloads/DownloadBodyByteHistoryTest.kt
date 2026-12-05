package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class DownloadBodyByteHistoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test fun countsByUtcCalendarDayBeforeAndAfterCheckpoint() {
        var now = 100L * DAY - 1
        val disk = Memory()
        val history = DownloadBodyByteHistory(disk) { now }
        history.record(19)
        now++
        history.record(5)
        history.record(0)
        history.record(-1)
        assertEquals(0, disk.writes)
        assertEquals(DownloadBodyByteTotals(5, 24, 24), history.totals())
        history.flush()
        history.flush()
        assertEquals(1, disk.writes)
        assertEquals(mapOf(99L to 19L, 100L to 5L), disk.days)
        assertEquals(DownloadBodyByteTotals(5, 24, 24), history.totals())
    }

    @Test fun displaysThirtyCalendarDaysAndPrunesBeyondNewRetention() {
        val disk = Memory(mapOf(38L to 9L, 39L to 3L, 70L to 1L, 71L to 2L, 93L to 4L, 94L to 8L, 100L to 16L))
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        assertEquals(DownloadBodyByteTotals(16, 24, 30), history.totals())
        assertEquals(setOf(39L, 70L, 71L, 93L, 94L, 100L), disk.days.keys)
    }

    @Test fun persistsAnonymousTotalsAcrossInstancesAndSaturatesSafely() {
        val file = folder.newFile()
        val disk = DownloadBodyByteFile(file)
        file.writeText("100:${Long.MAX_VALUE - 1}")
        DownloadBodyByteHistory(disk) { 100L * DAY }.apply {
            record(7)
            flush()
        }
        val reopened = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { 100L * DAY }
        assertEquals(DownloadBodyByteTotals(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE), reopened.totals())
        assertEquals("v2:101\n100:${Long.MAX_VALUE}", file.readText())
        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
    }

    @Test fun badSnapshotsDoNotMasqueradeAsNoReads() {
        val file = folder.newFile()
        for (entry in listOf("100:5\n100:9", "100:-4", "100:5:1", "0".repeat(8193),
                "v2:x", "v3:101", "v2:101\n100:3\n100:4", "v2:${Long.MAX_VALUE}",
                (0..30).joinToString("\n") { "$it:1" },
                "v2:101\n" + (0..124).joinToString("\n") { "$it:1" })) {
            file.writeText(entry)
            assertTrue(runCatching { DownloadBodyByteFile(file).read() }.exceptionOrNull() is IOException)
            val history = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { 100L * DAY }
            assertTrue(runCatching { history.budgetUsage() }.exceptionOrNull() is IOException)
        }
    }

    @Test fun upgradeReadsThirtyLegacyDaysWithoutInventingTheMissingFirstDayOfMonth() {
        val file = folder.newFile()
        var now = Instant.parse("2026-03-31T10:00:00Z").toEpochMilli()
        val currentDay = downloadUtcDay(now)
        file.writeText((currentDay - 29..currentDay).joinToString("\n") { "$it:2" })
        val history = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }
        val upgraded = history.budgetUsage()
        assertEquals(2L, upgraded.todayBytes)
        assertEquals(60L, upgraded.monthBytes)
        assertFalse(upgraded.hasFullDayCoverage)
        assertFalse(upgraded.hasFullMonthCoverage)
        assertEquals(upgraded.period.nextUtcMonthAtMillis, DownloadTrafficBudgetTargets(monthBytes = 60).resetAt(upgraded))
        history.flush() // Preserve the coverage marker even with no newly downloaded bytes.
        now = Instant.parse("2026-04-01T00:00:00Z").toEpochMilli()
        val afterRestart = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }
        val april = afterRestart.budgetUsage()
        assertEquals(0L, april.monthBytes)
        assertTrue(april.hasFullDayCoverage)
        assertTrue(april.hasFullMonthCoverage)
        assertEquals(58L, afterRestart.totals().thirtyDays)
    }

    @Test fun fullCalendarMonthUsesAllThirtyOneDaysAndKeepsThirtyDayAnalytics() {
        val file = folder.newFile()
        val jan1 = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        var now = jan1 - DAY
        val history = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }
        history.flush()
        for (offset in 0L..30L) {
            now = jan1 + offset * DAY
            history.record(1)
        }
        assertEquals(31L, history.budgetUsage().monthBytes)
        assertEquals(30L, history.totals().thirtyDays)
        history.flush()
        val afterRestart = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }.budgetUsage()
        assertEquals(31L, afterRestart.monthBytes)
        assertTrue(afterRestart.hasFullMonthCoverage)
    }

    @Test fun backwardClockKeepsNearbyFutureBucketsWithoutCountingThemEarly() {
        val file = folder.newFile()
        var now = Instant.parse("2024-01-30T10:00:00Z").toEpochMilli()
        val history = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }
        history.flush()
        fun setTime(instant: String) { now = Instant.parse(instant).toEpochMilli() }
        setTime("2024-02-29T23:00:00Z")
        history.record(17)
        setTime("2024-03-01T01:00:00Z")
        history.record(19)
        history.flush()
        setTime("2024-02-29T23:55:00Z")
        history.record(1)
        assertEquals(18L, history.budgetUsage().monthBytes)
        assertTrue(history.budgetUsage().hasFullMonthCoverage)
        history.flush()
        setTime("2024-03-01T00:00:00Z")
        val restarted = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { now }
        assertEquals(19L, restarted.budgetUsage().todayBytes)
        assertEquals(19L, restarted.budgetUsage().monthBytes)
    }

    @Test fun snapshotsShareCachedDurableStateAndIncludePendingBeforeCheckpoint() {
        val disk = Memory(mapOf(100L to 7L))
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        history.record(3)
        repeat(12) { assertEquals(10L, history.budgetUsage().todayBytes) }
        assertEquals(0, disk.writes)
        history.flush()
        repeat(12) { assertEquals(10L, history.budgetUsage().todayBytes) }
        assertEquals(1, disk.writes)
        assertEquals(1, disk.reads)
    }

    @Test fun droppingAnOldBucketDoesNotReportFullCoverageAfterADeepClockRollback() {
        var now = 70L * DAY
        val disk = Memory()
        val history = DownloadBodyByteHistory(disk) { now }
        history.flush()
        now = 71L * DAY
        history.record(3)
        history.flush()
        now = 150L * DAY
        history.flush()
        assertTrue(disk.days.isEmpty())
        now = 71L * DAY
        val afterRestart = DownloadBodyByteHistory(disk) { now }.budgetUsage()
        assertEquals(0L, afterRestart.todayBytes)
        assertFalse(afterRestart.hasFullDayCoverage)
        assertFalse(afterRestart.hasFullMonthCoverage)
    }

    @Test fun failedCheckpointRestoresBufferAndDoesNotDuplicateNextWrite() {
        val disk = Memory(mapOf(100L to 10L)).apply { rejectWrite = true }
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        history.record(3)
        assertTrue(runCatching { history.flush() }.exceptionOrNull() is IOException)
        history.record(7)
        assertEquals(DownloadBodyByteTotals(20, 20, 20), history.totals())
        disk.rejectWrite = false
        history.flush()
        assertEquals(mapOf(100L to 20L), disk.days)
        assertEquals(DownloadBodyByteTotals(20, 20, 20), history.totals())
    }

    @Test fun writesDoNotHoldTheTransferReadLock() {
        val enteredWrite = CountDownLatch(1)
        val resumeWrite = CountDownLatch(1)
        val disk = object : Memory() {
            override fun write(snapshot: DownloadBodyByteSnapshot) {
                enteredWrite.countDown()
                check(resumeWrite.await(5, TimeUnit.SECONDS))
                super.write(snapshot)
            }
        }
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        history.record(3)
        val flusher = thread { history.flush() }
        val recorded = CountDownLatch(1)
        try {
            assertTrue(enteredWrite.await(5, TimeUnit.SECONDS))
            val recorder = thread {
                history.record(4)
                recorded.countDown()
            }
            assertTrue(recorded.await(2, TimeUnit.SECONDS))
            recorder.join()
        } finally {
            resumeWrite.countDown()
            flusher.join()
        }
        assertEquals(DownloadBodyByteTotals(7, 7, 7), history.totals())
    }

    @Test fun rangeBytesAreRecordedBeforePacingAndWhenPacingAborts() = runBlocking {
        val disk = Memory()
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        val received = byteArrayOf(31, 32, 33, 34)
        val pacer = object : DownloadChunkPacer {
            override fun readSize(remaining: Int) = 1
            override suspend fun consume(bytes: Int) {
                assertEquals(1L, history.totals().today)
                throw InterruptedIOException("pacer stopped")
            }
        }
        DownloadRangeWindowTest.Loopback(received, received.size, AtomicLong()).use { server ->
            val transfer = rangeTransfer(server, pacer, history)
            assertTrue(runCatching { transfer.read(0L..3L) }.exceptionOrNull() is InterruptedIOException)
            assertEquals(1L, history.totals().today)
        }
    }

    @Test fun rangeRetryCountsOnlyBytesReadEvenIfTheFirstRangeFails() = runBlocking {
        val history = DownloadBodyByteHistory(Memory()) { 100L * DAY }
        val received = byteArrayOf(31, 32, 33, 34)
        val pacer = DownloadGlobalLimiter { 0 }
        DownloadRangeWindowTest.Loopback(received, received.size, AtomicLong()) {
            DownloadRangeWindowTest.Response.TRUNCATED
        }.use { server ->
            assertTrue(runCatching { rangeTransfer(server, pacer, history).read(0L..3L) }.exceptionOrNull() is IOException)
            assertEquals(3L, history.totals().today)
        }
        DownloadRangeWindowTest.Loopback(received, received.size, AtomicLong()).use { server ->
            rangeTransfer(server, pacer, history).read(0L..3L)
            assertEquals(7L, history.totals().today)
        }
    }

    private fun rangeTransfer(
        server: DownloadRangeWindowTest.Loopback, pacer: DownloadChunkPacer, history: DownloadBodyByteHistory,
    ) = DownloadRanges.Transfer(
        server.url, emptyMap(), 0, server.data.size.toLong(), "\"fixture\"", pacer, server.url,
        isDownloading = { true }, write = {}, sync = {}, publish = { _, _, _ -> },
        onBodyBytesRead = history::record,
    )

    private open class Memory(var days: Map<Long, Long> = emptyMap()) : DownloadBodyBytePersistence {
        var coverageFrom: Long? = null
        var reads = 0
        var writes = 0
        var rejectWrite = false

        override fun read(): DownloadBodyByteSnapshot {
            reads++
            return DownloadBodyByteSnapshot(days, coverageFrom)
        }
        override fun write(snapshot: DownloadBodyByteSnapshot) {
            if (rejectWrite) throw IOException("local storage unavailable")
            days = snapshot.days.toMap()
            coverageFrom = snapshot.fullCoverageFromUtcDay
            writes++
        }
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
