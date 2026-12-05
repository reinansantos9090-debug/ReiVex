package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InterruptedIOException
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

    @Test fun retainsThirtyCalendarDaysAndPrunesOldRecordsFromDisk() {
        val disk = Memory(mapOf(70L to 1L, 71L to 2L, 93L to 4L, 94L to 8L, 100L to 16L))
        val history = DownloadBodyByteHistory(disk) { 100L * DAY }
        assertEquals(DownloadBodyByteTotals(16, 24, 30), history.totals())
        assertEquals(setOf(71L, 93L, 94L, 100L), disk.days.keys)
    }

    @Test fun persistsAnonymousTotalsAcrossInstancesAndSaturatesSafely() {
        val file = folder.newFile()
        val disk = DownloadBodyByteFile(file)
        disk.write(mapOf(100L to Long.MAX_VALUE - 1))
        DownloadBodyByteHistory(disk) { 100L * DAY }.apply {
            record(7)
            flush()
        }
        val reopened = DownloadBodyByteHistory(DownloadBodyByteFile(file)) { 100L * DAY }
        assertEquals(DownloadBodyByteTotals(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE), reopened.totals())
        assertEquals("100:${Long.MAX_VALUE}", file.readText())
        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
    }

    @Test fun badSnapshotsDoNotMasqueradeAsNoReads() {
        val file = folder.newFile()
        for (entry in listOf("100:5\n100:9", "100:-4", "100:5:1", "0".repeat(2049))) {
            file.writeText(entry)
            assertTrue(runCatching { DownloadBodyByteFile(file).read() }.exceptionOrNull() is IOException)
        }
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
            override fun write(days: Map<Long, Long>) {
                enteredWrite.countDown()
                check(resumeWrite.await(5, TimeUnit.SECONDS))
                super.write(days)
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
        var writes = 0
        var rejectWrite = false

        override fun read() = days
        override fun write(days: Map<Long, Long>) {
            if (rejectWrite) throw IOException("local storage unavailable")
            this.days = days.toMap()
            writes++
        }
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
