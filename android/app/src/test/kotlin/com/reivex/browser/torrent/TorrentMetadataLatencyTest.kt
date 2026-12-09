package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorrentMetadataLatencyTest {
    @Test fun measuresEachPhaseAgainstTheSameMonotonicSessionStart() {
        var nanoTime = Long.MAX_VALUE - 1_000_000L
        val trace = TorrentMetadataLatency { nanoTime }
        fun advanceMs(ms: Long) { nanoTime += ms * 1_000_000L }
        trace.beginSession()
        advanceMs(2) // nanoTime is arbitrary and can wrap.
        trace.sessionReady()
        advanceMs(1)
        trace.discoveryStarted()
        trace.observeConnectedPeers(0)
        assertNull(trace.timings().firstPeerObservedMs)
        advanceMs(500)
        trace.observeConnectedPeers(2)
        advanceMs(500)
        trace.observeConnectedPeers(4)
        trace.metadataVerified()
        advanceMs(4)
        trace.cleanupStarted()
        advanceMs(750)
        trace.cleanupCompleted()
        assertEquals(TorrentMetadataLatency.Timings(2, 3, 503, 1003, 1007, 1757), trace.timings())
    }

    @Test fun failureLeavesUnknownPhasesEmpty() {
        var nanoTime = 0L
        val trace = TorrentMetadataLatency { nanoTime }
        trace.beginSession()
        nanoTime = 7_000_000L
        trace.cleanupStarted()
        assertEquals(TorrentMetadataLatency.Timings(null, null, null, null, 7, null), trace.timings())
    }

    @Test fun previewConnectionCapUsesBothUserLimitsAndItsOwnCeiling() {
        assertEquals(12, TorrentOptions().magnetPreviewConnectionLimit())
        assertEquals(5, TorrentOptions(globalConnections = 10, perTorrentConnections = 5).magnetPreviewConnectionLimit())
        assertEquals(10, TorrentOptions(globalConnections = 10, perTorrentConnections = 80).magnetPreviewConnectionLimit())
    }
}
