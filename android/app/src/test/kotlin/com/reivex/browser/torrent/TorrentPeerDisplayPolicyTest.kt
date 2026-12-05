package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorrentPeerDisplayPolicyTest {
    @Test fun normalizesClientLabelsAndKeepsOnlySafeRealMeasurements() {
        val result = TorrentPeerDisplayPolicy.project(listOf(
            TorrentPeerDisplayPolicy.PeerSnapshot("  Client\n  build\u0000  ", 12, 4, 0.75f),
            TorrentPeerDisplayPolicy.PeerSnapshot("\n\t", -1, null, Float.NaN),
        ))
        assertEquals("Client build", result.rows[0].clientLabel)
        assertEquals(12, result.rows[0].downloadBytesPerSecond)
        assertEquals(4, result.rows[0].uploadBytesPerSecond)
        assertEquals(0.75f, result.rows[0].progress!!, 0f)
        assertEquals("Unknown client", result.rows[1].clientLabel)
        assertNull(result.rows[1].downloadBytesPerSecond)
        assertNull(result.rows[1].uploadBytesPerSecond)
        assertNull(result.rows[1].progress)
    }

    @Test fun missingAndEmptySnapshotsProduceNoRows() {
        assertEquals(TorrentPeerDisplayPolicy.Result(emptyList(), 0), TorrentPeerDisplayPolicy.project(null))
        assertEquals(TorrentPeerDisplayPolicy.Result(emptyList(), 0), TorrentPeerDisplayPolicy.project(emptyList()))
    }

    @Test fun veryLargeSnapshotsAreBoundedAndReportOmittedRows() {
        val peers = List(TorrentPeerDisplayPolicy.MAX_ROWS + 25) {
            TorrentPeerDisplayPolicy.PeerSnapshot("peer-client-$it", it, it, 0.5f)
        }
        val result = TorrentPeerDisplayPolicy.project(peers)
        assertEquals(TorrentPeerDisplayPolicy.MAX_ROWS, result.rows.size)
        assertEquals(25, result.omittedCount)
        assertEquals("peer-client-0", result.rows.first().clientLabel)
    }

    @Test fun labelsAndProgressAreBoundedAndOutOfRangeValuesAreOmitted() {
        val label = "x".repeat(TorrentPeerDisplayPolicy.MAX_CLIENT_LABEL_CHARS + 50)
        val row = TorrentPeerDisplayPolicy.project(listOf(
            TorrentPeerDisplayPolicy.PeerSnapshot(label, null, null, 1.5f),
        )).rows.single()
        assertEquals(TorrentPeerDisplayPolicy.MAX_CLIENT_LABEL_CHARS, row.clientLabel.length)
        assertNull(row.progress)
    }
}
