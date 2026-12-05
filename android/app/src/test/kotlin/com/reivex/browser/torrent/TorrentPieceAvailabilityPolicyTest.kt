package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TorrentPieceAvailabilityPolicyTest {
    @Test fun bucketsPreserveCoverageAndPeerCopyDistribution() {
        val result = TorrentPieceAvailabilityPolicy.aggregate(
            expectedPieces = 8,
            availability = intArrayOf(0, 1, 2, 2, 0, 0, 1, 0),
            connectedPeers = 2,
            isSeeding = false,
        ) as TorrentPieceAvailabilityPolicy.Snapshot.Measured

        assertEquals(2, result.connectedPeers)
        assertEquals(8, result.totalPieces)
        assertEquals(4, result.piecesAdvertised)
        assertEquals(2, result.maxPeerCopies)
        assertEquals(
            listOf(
                TorrentPieceAvailabilityPolicy.Bucket(1, 0, 0, 0),
                TorrentPieceAvailabilityPolicy.Bucket(1, 1, 1, 1),
                TorrentPieceAvailabilityPolicy.Bucket(1, 1, 2, 2),
                TorrentPieceAvailabilityPolicy.Bucket(1, 1, 2, 2),
                TorrentPieceAvailabilityPolicy.Bucket(1, 0, 0, 0),
                TorrentPieceAvailabilityPolicy.Bucket(1, 0, 0, 0),
                TorrentPieceAvailabilityPolicy.Bucket(1, 1, 1, 1),
                TorrentPieceAvailabilityPolicy.Bucket(1, 0, 0, 0),
            ),
            result.buckets,
        )
    }

    @Test fun realAllZeroSampleIsDistinctFromNoSample() {
        val measuredZero = TorrentPieceAvailabilityPolicy.aggregate(3, intArrayOf(0, 0, 0), 2, false)
        assertEquals(
            TorrentPieceAvailabilityPolicy.Snapshot.Measured(
                2,
                List(3) { TorrentPieceAvailabilityPolicy.Bucket(1, 0, 0, 0) },
            ),
            measuredZero,
        )
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(3, null, 2, false))
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(3, intArrayOf(0, 0, 0), 0, false))
    }

    @Test fun rejectsUnavailableOrMalformedSourcesInsteadOfInventingZeros() {
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(2, intArrayOf(0), 1, false))
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(2, intArrayOf(0, -1), 1, false))
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(2, intArrayOf(0, 2), 1, false))
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(2, intArrayOf(0, 0), 1, true))
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.Unavailable,
            TorrentPieceAvailabilityPolicy.aggregate(0, intArrayOf(), 1, false))
    }

    @Test fun boundsNativePieceBudgetAndAggregatedRows() {
        assertSame(TorrentPieceAvailabilityPolicy.Snapshot.TooLarge,
            TorrentPieceAvailabilityPolicy.aggregate(
                TorrentPieceAvailabilityPolicy.MAX_PIECES + 1, null, 4, false,
            ))

        val limit = TorrentPieceAvailabilityPolicy.MAX_PIECES
        val values = IntArray(limit) { if (it % 2 == 0) 1 else 0 }
        val result = TorrentPieceAvailabilityPolicy.aggregate(limit, values, 3, false)
            as TorrentPieceAvailabilityPolicy.Snapshot.Measured
        assertEquals(TorrentPieceAvailabilityPolicy.MAX_BUCKETS, result.buckets.size)
        assertEquals(limit, result.totalPieces)
        assertEquals(limit / 2, result.piecesAdvertised)
    }
}
