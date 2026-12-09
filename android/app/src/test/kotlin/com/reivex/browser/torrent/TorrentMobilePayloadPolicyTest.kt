package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentMobilePayloadPolicyTest {
    @Test fun sumsOnlyValidatedSelectedOriginalFileIndices() {
        val a = TorrentMember("selected.bin", 2L * 1024 * 1024, index = 4)
        val b = TorrentMember("unselected.bin", 100L * 1024 * 1024, index = 9)
        assertEquals(a.length, selectedTorrentPayloadBytes(selectTorrentMembers(listOf(a, b), setOf(4))))
        assertEquals(a.length + b.length, selectedTorrentPayloadBytes(selectTorrentMembers(listOf(a, b), null)))
    }

    @Test fun preventsUnknownAndOversizedOnRestrictedNetworkButAllowsExactBoundary() = runBlocking {
        var restricted = true
        val policy = TorrentMobilePayloadPolicy({ 10L }, { restricted })
        assertEquals(TorrentMobilePayloadHold(null), policy.holdFor(null))
        assertEquals(TorrentMobilePayloadHold(11L), policy.holdFor(11L))
        assertNull(policy.holdFor(10L))
        restricted = false
        assertNull(policy.holdFor(null))
        assertNull(policy.holdFor(11L))
    }

    @Test fun livePreferenceUpdatesAndNetworkSwitchDoNotRequireNewJob() = runBlocking {
        var now = 0L
        var limit = 0L
        var restricted = false
        val policy = TorrentMobilePayloadPolicy({ limit }, { restricted }, { now })
        assertNull(policy.holdFor(20L))
        limit = 15L
        restricted = true
        now += 4_000L
        val held = policy.holdFor(20L)
        assertEquals(TorrentMobilePayloadHold(20L), held)
        val job = TorrentJob("id", "Torrent", TorrentPhase.DOWNLOADING, downloaded = 3, total = 20)
        val deferred = job.waitForMobileTorrent(checkNotNull(held))
        assertEquals(TorrentPhase.QUEUED, deferred.phase)
        assertEquals(3L, deferred.downloaded)
        assertEquals(20L, deferred.total)
        assertEquals("", deferred.error)
        assertTrue(deferred.mobilePayloadHold != null)
        assertFalse(job.mobilePayloadHold != null)
    }
}
