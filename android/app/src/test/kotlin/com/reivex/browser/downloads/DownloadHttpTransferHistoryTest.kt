package com.reivex.browser.downloads

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class DownloadHttpTransferHistoryTest {
    private var now = 0L
    private val a = UUID(0L, 1L)
    private val b = UUID(0L, 2L)

    @Test fun distinguishesUnmeasuredStallAndReadAndUsesActualElapsedDuration() {
        val history = DownloadHttpTransferHistory({ now })
        val attempt = history.start(a, 4)!!
        attempt.record(10) // No body reception yet.
        now = 250
        attempt.setMeasuring(true)
        attempt.record(750)
        now = 750
        history.sampleActive()
        now = 2_750
        attempt.setMeasuring(false)
        attempt.record(100) // Not a measured body phase.
        now = 3_000
        attempt.close()

        val snapshot = history.snapshot(a, 4)!!
        assertEquals(listOf(null, 750L, 0L, null), snapshot.samples.map { it.bytes })
        assertEquals(listOf(null, 1500L, 0L, null), snapshot.samples.map { it.bytesPerSecond })
        assertEquals(750L, snapshot.receivedBytes)
        assertFalse(snapshot.active)
    }

    @Test fun finishesShortAttemptExactlyOnceEvenWhenTheClockHasNotAdvanced() {
        val history = DownloadHttpTransferHistory({ now })
        val attempt = history.start(a, 0)!!
        attempt.setMeasuring(true)
        attempt.record(18)
        attempt.close()
        now = 1_000
        attempt.close()
        history.sampleActive()
        assertEquals(18L, history.snapshot(a, 0)!!.receivedBytes)
        assertTrue(history.snapshot(a, 0)!!.samples.isEmpty())
        assertFalse(history.snapshot(a, 0)!!.active)
    }

    @Test fun readsOnlyTheFailedAttemptBytesWithoutRequiringACompleteRateSample() {
        val history = DownloadHttpTransferHistory({ now })
        val attempt = history.start(a, 4)!!
        assertNull(attempt.finishAndReadReceivedBytes(5))
        assertTrue(history.snapshot(a, 4)!!.active)
        attempt.recordAndStartMeasuring(18)
        attempt.close()
        assertEquals(18L as Long?, attempt.finishAndReadReceivedBytes(4))
        attempt.recordAndStartMeasuring(100)
        assertEquals(18L as Long?, attempt.finishAndReadReceivedBytes(4))
        assertTrue(history.snapshot(a, 4)!!.samples.isEmpty())
        assertNull(history.start(b, 1)!!.finishAndReadReceivedBytes(1))
    }

    @Test fun isolatesReplacementInSameGenerationAndRejectsKnownStaleGeneration() {
        val history = DownloadHttpTransferHistory({ now })
        val first = history.start(a, 4)!!
        first.setMeasuring(true)
        first.record(1000)
        val second = history.start(a, 4)!!
        first.record(2000)
        first.close()
        assertEquals(0L, history.snapshot(a, 4)!!.receivedBytes)
        assertTrue(history.snapshot(a, 4)!!.active)
        second.setMeasuring(true)
        second.record(50)
        now = 100
        second.close()
        assertEquals(listOf(500L), history.snapshot(a, 4)!!.samples.map { it.bytesPerSecond })
        assertNotNull(history.start(a, 5))
        assertNull(history.start(a, 4))
        assertNull(history.snapshot(a, 4))
    }

    @Test fun boundsSeriesAndRegistryPreservingActiveAndExpiringFinished() {
        val history = DownloadHttpTransferHistory({ now }, maxTransfers = 1, maxSamples = 2, retentionMillis = 20)
        val attempt = history.start(a, 0)!!
        attempt.setMeasuring(true)
        assertNull(history.start(b, 0))
        repeat(4) {
            now++
            attempt.record(1)
            history.sampleActive()
        }
        assertEquals(listOf(3L, 4L), history.snapshot(a, 0)!!.samples.map { it.endElapsedMillis })
        attempt.close()
        val next = history.start(b, 0)!!
        assertNull(history.snapshot(a, 0))
        next.close()
        now += 20
        assertNull(history.snapshot(b, 0))
    }

    @Test fun startsMeasuringOnceForConcurrentFirstParallelReads() {
        val clockReads = AtomicInteger()
        val history = DownloadHttpTransferHistory({ clockReads.incrementAndGet(); now })
        val attempt = history.start(a, 0)!!
        attempt.recordAndStartMeasuring(0)
        attempt.recordAndStartMeasuring(-1)
        assertEquals(1, clockReads.get())
        now = 100
        val go = CountDownLatch(1)
        val workers = List(4) {
            thread {
                go.await()
                repeat(250) { attempt.recordAndStartMeasuring(4) }
            }
        }
        go.countDown()
        workers.forEach { it.join() }
        assertEquals(2, clockReads.get())
        now = 600
        attempt.close()

        val snapshot = history.snapshot(a, 0)!!
        assertEquals(4_000L, snapshot.receivedBytes)
        assertEquals(listOf(null, 8_000L), snapshot.samples.map { it.bytesPerSecond })
        assertEquals(listOf(100L, 600L), snapshot.samples.map { it.endElapsedMillis })
    }

    @Test fun recordsConcurrentRangeReadsWithoutDroppingBytes() {
        val history = DownloadHttpTransferHistory({ now })
        val attempt = history.start(a, 0)!!
        attempt.setMeasuring(true)
        val go = CountDownLatch(1)
        val workers = List(4) {
            thread {
                go.await()
                repeat(250) { attempt.record(4) }
            }
        }
        go.countDown()
        workers.forEach { it.join() }
        now = 500
        attempt.close()
        val snapshot = history.snapshot(a, 0)!!
        assertEquals(4_000L, snapshot.receivedBytes)
        assertEquals(8_000L, snapshot.samples.single().bytesPerSecond)
    }
}
