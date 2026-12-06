package com.reivex.browser.torrent

import org.junit.Assert.*
import org.junit.Test

class TorrentTrackerStatusInspectionTest {
    @Test fun unknownIsNotASuccessAndUpdatesPreserveFailure() {
        assertEquals(TorrentTrackerStatus.UNKNOWN, torrentTrackerStatus(false, false, false))
        assertEquals(TorrentTrackerStatus.PREVIOUS_REPLY, torrentTrackerStatus(true, false, false))
        assertEquals(TorrentTrackerStatus.UPDATING, torrentTrackerStatus(false, true, false))
        assertEquals(TorrentTrackerStatus.REPORTED_FAILURE, torrentTrackerStatus(true, false, true))
        assertEquals(TorrentTrackerStatus.UPDATING_WITH_FAILURE, torrentTrackerStatus(true, true, true))
    }

    @Test fun privateUrlAndOpaqueAssociationNeverAppearInDiagnostics() {
        val inspection = TorrentTrackerStatusInspection()
        val lease = inspection.open("task")
        val url = "https://private.invalid/fake-path/announce?token=private-test-token"
        val row = lease.row(url, 1, true, false, true, false)
        val digest = requireNotNull(row.association)
        assertEquals(lease.keyFor(url), digest)
        assertNotEquals(lease.keyFor(url + "a"), digest)
        assertNotEquals(inspection.open("task").keyFor(url), digest)
        for (secret in listOf("private.invalid", "fake-path", "private-test-token", digest))
            assertFalse(row.toString().contains(secret))
        assertNull(lease.keyFor(""))
        assertNull(lease.keyFor("x".repeat(2049)))
    }

    @Test fun foregroundLeaseThrottlesPollingAndExpiresOldSnapshots() {
        var now = 100L
        val inspection = TorrentTrackerStatusInspection { now }
        val data = TorrentTrackerStatusSnapshot(emptyList(), 0)
        var hits = 0
        fun read(lease: TorrentTrackerStatusInspection.Lease): TorrentTrackerStatusSnapshot {
            assertEquals("task", lease.torrentId)
            hits++
            return data
        }
        inspection.sample("task", ::read)
        val lease = inspection.open("task")
        inspection.sample("another", ::read)
        assertEquals(0, hits)
        inspection.sample("task", ::read)
        assertSame(data, inspection.reviews.value!!.currentSnapshot(now))
        now += 2_999_999_999L
        inspection.sample("task", ::read)
        assertEquals(1, hits)
        now += 1L
        inspection.sample("task", ::read)
        assertEquals(2, hits)
        now += 7_000_000_000L
        assertNull(inspection.reviews.value!!.currentSnapshot(now))
        inspection.close(lease)
        inspection.sample("task", ::read)
        assertEquals(2, hits)
        assertNull(inspection.reviews.value)
    }

    @Test fun runnerExitOrLeaseReplacementInvalidatesInFlightRead() {
        val inspection = TorrentTrackerStatusInspection { 100L }
        val data = TorrentTrackerStatusSnapshot(emptyList(), 0)
        val first = inspection.open("first")
        inspection.sample("first") { inspection.clear("first"); data }
        assertTrue(inspection.reviews.value!!.inactive)
        assertNull(inspection.reviews.value!!.currentSnapshot(100L))
        inspection.sample("first") { error("inactive task must not sample") }
        inspection.activate("first")
        inspection.sample("first") { data }
        assertSame(data, inspection.reviews.value!!.currentSnapshot(100L))
        val current = inspection.open("current")
        inspection.close(first)
        assertSame(current, inspection.reviews.value!!.lease)
        inspection.sample("current") { inspection.open("replacement"); data }
        assertEquals("replacement", inspection.reviews.value!!.lease.torrentId)
        assertNull(inspection.reviews.value!!.currentSnapshot(100L))
    }

    @Test fun nativeFailureRemovesOldSnapshotWithoutLeakingItsText() {
        var now = 100L
        val inspection = TorrentTrackerStatusInspection { now }
        inspection.open("task")
        inspection.sample("task") { TorrentTrackerStatusSnapshot(emptyList(), 0) }
        now += 3_000_000_000L
        inspection.sample("task") { throw UnsatisfiedLinkError("private message") }
        assertTrue(inspection.reviews.value!!.unavailable)
        assertNull(inspection.reviews.value!!.currentSnapshot(now))
        assertFalse(inspection.reviews.value.toString().contains("private message"))
    }
}
