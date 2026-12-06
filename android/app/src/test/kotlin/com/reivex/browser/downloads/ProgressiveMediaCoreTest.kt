package com.reivex.browser.downloads

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
class ProgressiveMediaCoreTest {
    private fun session(
        state: () -> String = { "DOWNLOADING" },
        generation: () -> Long = { 7L },
    ) = ProgressiveDownloadSession(
        ProgressiveMediaKey("00000000-0000-0000-0000-000000000007", 23L),
        Uri.parse("content://com.reivex.browser.downloads/00000000-0000-0000-0000-000000000007/episode.mp4"),
        refreshObserved = { ProgressiveObservedState(state(), generation(), 100L) },
        readerFactory = { object : ProgressiveByteReader {
            override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int) = -1
            override fun close() = Unit
        } },
    ).also {
        it.reset(7L)
        it.configure(7L, 100L, rangeSafe = true)
    }

    @Test fun intervalsMergeAdjacentBytesAndNeverTreatSparseLengthAsAvailability() {
        val available = ProgressiveRangeSet()
            .add(ProgressiveByteRange(16L, 32L))
            .add(ProgressiveByteRange(0L, 16L))
            .add(ProgressiveByteRange(40L, 48L))

        assertEquals(listOf(ProgressiveByteRange(0L, 32L), ProgressiveByteRange(40L, 48L)), available.ranges)
        assertEquals(32L, available.contiguousPrefix)
        assertEquals(ProgressiveByteRange(32L, 40L), available.firstGap(32L, 100L, 16L))
        assertEquals(8L, available.availableBytes - available.contiguousPrefix)
        assertFalse(available.isComplete(100L))
        assertNull(available.rangeAt(32L))
    }

    @Test fun seekRequestsAreUrgentBoundedAndDoNotDuplicateReservedOrCommittedBytes() {
        val session = session()
        assertEquals(ProgressiveByteRange(0L, 10L), session.reserveSequential(100L, 10L))

        session.requestUrgent(50L, 20)
        assertEquals(ProgressiveByteRange(50L, 60L), session.reserveUrgent(10L))
        session.requestUrgent(50L, 20)
        assertNull(session.reserveUrgent(10L))
        assertEquals(ProgressiveByteRange(10L, 20L), session.reserveSequential(100L, 10L))

        session.publishCommitted(ProgressiveByteRange(50L, 60L), 100L)
        session.requestUrgent(60L, 20)
        assertEquals(ProgressiveByteRange(60L, 70L), session.reserveUrgent(10L))
    }

    @Test fun sparseSeekAndSequentialRequestsStopAtNextConfirmedOrReservedBytes() {
        val session = session()
        session.publishCommitted(ProgressiveByteRange(0L, 15L), 100L)
        session.publishCommitted(ProgressiveByteRange(35L, 50L), 100L)
        session.requestUrgent(62L, 10)
        assertEquals(ProgressiveByteRange(62L, 72L), session.reserveUrgent(30L))
        session.requestUrgent(51L, 35)
        assertEquals(ProgressiveByteRange(51L, 62L), session.reserveUrgent(30L))
        assertEquals(ProgressiveByteRange(15L, 35L), session.reserveSequential(100L, 40L))
        assertEquals(ProgressiveByteRange(50L, 51L), session.reserveSequential(100L, 40L))
        assertEquals(ProgressiveByteRange(72L, 90L), session.reserveSequential(100L, 40L))
        assertEquals(ProgressiveByteRange(90L, 100L), session.reserveSequential(100L, 40L))
        assertNull(session.reserveSequential(100L, 40L))
    }

    @Test fun readWaitDistinguishesAvailableBytesGapsSuccessfulEofPauseAndTimeout() {
        var state = "DOWNLOADING"
        val session = session(state = { state })
        session.publishCommitted(ProgressiveByteRange(0L, 8L), 100L)
        val beginning = session.awaitWindow(0L, 16, 5, { false }, 1) as ProgressiveReadWindow.Data
        assertEquals(8, beginning.length)
        assertTrue(session.isWindowCurrent(0L, beginning))
        assertThrows(ProgressiveReadUnavailableException::class.java) {
            session.awaitWindow(8L, 1, 2, { false }, 1)
        }.also { assertEquals(ProgressiveUnavailableReason.READ_TIMEOUT, it.reason) }

        state = "PAUSED"
        assertThrows(ProgressiveReadPausedException::class.java) {
            session.awaitWindow(8L, 1, 50, { false }, 1)
        }

        state = "VERIFYING"
        session.publishCommitted(ProgressiveByteRange(8L, 100L), 100L)
        assertEquals(ProgressiveReadWindow.End, session.awaitWindow(100L, 1, 5, { false }, 1))

        state = "ERROR"
        assertThrows(ProgressiveReadUnavailableException::class.java) {
            session.awaitWindow(100L, 1, 5, { false }, 1)
        }.also { assertEquals(ProgressiveUnavailableReason.FAILED, it.reason) }
    }

    @Test fun waitingForRetryStillServesLocalBytesAndAwaitsTheNewWindow() {
        val session = session(state = { "WAITING" })
        session.publishCommitted(ProgressiveByteRange(0L, 12L), 100L)
        assertEquals(12, (session.awaitWindow(0L, 50, 20, { false }) as ProgressiveReadWindow.Data).length)
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val waiting = java.util.concurrent.CountDownLatch(1)
        try {
            val pending = executor.submit<ProgressiveReadWindow> {
                session.awaitWindow(60L, 6, 2_000L, { waiting.countDown(); false }, 5L)
            }
            assertTrue(waiting.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(pending.isDone)
            session.publishCommitted(ProgressiveByteRange(60L, 66L), 100L)
            assertEquals(6, (pending.get(2, java.util.concurrent.TimeUnit.SECONDS) as ProgressiveReadWindow.Data).length)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun sameGenerationTrimInvalidatesPromisedDataButPreservesEarlierBytes() {
        val session = session()
        session.publishCommitted(ProgressiveByteRange(0L, 12L), 100L)
        session.publishCommitted(ProgressiveByteRange(60L, 72L), 100L)
        val oldWindow = session.awaitWindow(60L, 12, 20, { false }) as ProgressiveReadWindow.Data
        assertTrue(session.isWindowCurrent(60L, oldWindow))
        session.invalidateAbove(12L, preparingRetry = true)
        assertEquals(7L, session.currentGeneration())
        assertFalse(session.isWindowCurrent(60L, oldWindow))
        assertFalse(session.setAssessmentIfWindowCurrent(60L, oldWindow,
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)))
        assertFalse(session.canRequestRanges())
        val first = session.awaitWindow(0L, 12, 20, { false }) as ProgressiveReadWindow.Data
        assertTrue(session.isWindowCurrent(0L, first))
        session.reset(8L)
        assertFalse(session.isWindowCurrent(0L, first))
    }

    @Test fun aClosedReadIsInterruptibleAndGenerationChangeNeverLooksLikeEof() {
        var generation = 7L
        val session = session(generation = { generation })
        assertThrows(ProgressiveReadInterruptedException::class.java) {
            session.awaitWindow(0L, 1, 50, { true }, 1)
        }

        generation = 8L
        assertThrows(ProgressiveReadInterruptedException::class.java) {
            session.awaitWindow(0L, 1, 50, { false }, 1, expectedGeneration = 7L)
        }
    }

    @Test fun aNewReaderRestoresOnlyDurableLocalPrefixWithoutRevivingAShrunkLiveGeneration() {
        val newSession = ProgressiveDownloadSession(
            ProgressiveMediaKey("00000000-0000-0000-0000-000000000007", 4L),
            Uri.parse("content://com.reivex.browser.downloads/video"),
            refreshObserved = { ProgressiveObservedState("PAUSED", 7L, 100L) },
            readerFactory = { error("restore does not read file contents") },
        )
        newSession.restorePersistedPrefix(generation = 7L, fileSize = 100L, persistedBytes = 12L, total = 100L)
        assertEquals(12L, newSession.contiguousBytes())
        assertEquals(12, (newSession.awaitWindow(0L, 60, 20, { false }) as ProgressiveReadWindow.Data).length)
        assertThrows(ProgressiveReadPausedException::class.java) {
            newSession.awaitWindow(12L, 1, 20, { false })
        }
        newSession.invalidateAbove(8L)
        newSession.restorePersistedPrefix(generation = 7L, fileSize = 100L, persistedBytes = 12L, total = 100L)
        assertEquals(8L, newSession.contiguousBytes())
    }

    @Test fun catalogHandleAndFileListRemainStableWhenDisplayNameChanges() {
        val item = DownloadItem(JSONObject()
            .put("id", "00000000-0000-0000-0000-000000000007")
            .put("episodeId", 23L)
            .put("virtualUri", "content://com.reivex.browser.downloads/00000000-0000-0000-0000-000000000007/episode.mp4")
            .put("name", "episode.mp4")
            .put("mime", "video/mp4"))
        val original = ProgressiveMediaContract.handle(item)

        item.json.put("name", "renamed-episode.mp4")

        assertEquals(original, ProgressiveMediaContract.handle(item))
        assertEquals(listOf(original), ProgressiveMediaContract.files(listOf(item)))
    }

    @Test fun readinessUsesOneBoundedCommittedLocalPrefixAndDistinguishesNotStarted() {
        val header = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x83.toByte(), 0x42, 0x86.toByte(), 0x81.toByte())
        val liveSession = ProgressiveDownloadSession(
            ProgressiveMediaKey("00000000-0000-0000-0000-000000000007", 24L),
            Uri.parse("content://com.reivex.browser.downloads/00000000-0000-0000-0000-000000000007/episode.mkv"),
            refreshObserved = { ProgressiveObservedState("DOWNLOADING", 3L, 10_000L) },
            readerFactory = { object : ProgressiveByteReader {
                override fun readAt(position: Long, bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = minOf(length, header.size - position.toInt())
                    if (count <= 0) return -1
                    header.copyInto(bytes, offset, position.toInt(), position.toInt() + count)
                    return count
                }
                override fun close() = Unit
            } },
        ).also {
            it.reset(3L)
            it.configure(3L, 10_000L, rangeSafe = true)
            it.publishCommitted(ProgressiveByteRange(0L, header.size.toLong()), 10_000L)
        }
        assertEquals(ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MATROSKA_STREAM),
            assessAvailablePrefix(liveSession).assessment)

        val empty = session(state = { "QUEUED" })
        assertEquals(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.NOT_STARTED),
            assessAvailablePrefix(empty).assessment)
    }
}
