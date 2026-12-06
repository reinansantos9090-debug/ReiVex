package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorrentPieceGraphPolicyTest {
    @Test
    fun measuresRealZeroWithoutTreatingMissingBitsAsZero() {
        val zero = TorrentPieceGraphPolicy.aggregate(4, 4) { false }
        assertEquals(TorrentPieceGraphPolicy.Snapshot.Measured(List(4) { TorrentPieceGraphPolicy.Bucket(1, 0) }), zero)
        assertEquals(TorrentPieceGraphPolicy.Snapshot.Unavailable, TorrentPieceGraphPolicy.aggregate(4, 0) {
            error("Missing bits must not be read")
        })
        assertEquals(TorrentPieceGraphPolicy.Snapshot.Unavailable, TorrentPieceGraphPolicy.aggregate(4, 3) {
            error("Mismatched bits must not be read")
        })
    }

    @Test
    fun placesEachBitExactlyOnceAndPreservesPieceOrder() {
        val visited = mutableListOf<Int>()
        val result = TorrentPieceGraphPolicy.aggregate(101, 101) {
            visited += it
            it == 0 || it == 100
        } as TorrentPieceGraphPolicy.Snapshot.Measured
        assertEquals((0..100).toList(), visited)
        assertEquals(48, result.buckets.size)
        assertEquals(101, result.total)
        assertEquals(2, result.verified)
        assertEquals(1, result.buckets.first().verified)
        assertEquals(1, result.buckets.last().verified)
        assertEquals(0, result.buckets.drop(1).dropLast(1).sumOf { it.verified })
    }

    @Test
    fun readsAtMostTheBitBudget() {
        val limit = TorrentPieceGraphPolicy.MAX_PIECES
        var reads = 0
        val result = TorrentPieceGraphPolicy.aggregate(limit, limit) { reads++; true }
            as TorrentPieceGraphPolicy.Snapshot.Measured
        assertEquals(limit, reads)
        assertEquals(limit, result.verified)
        assertEquals(TorrentPieceGraphPolicy.Snapshot.TooLarge, TorrentPieceGraphPolicy.aggregate(limit + 1, limit + 1) {
            error("Oversized bitfield must not be read")
        })
    }

    @Test
    fun requiresMatchingVisibleLeaseAndDropsSamplesAfterClosingOrFinishing() {
        val inspection = TorrentPieceInspection()
        val target = inspection.target("selected")
        assertNull(target.claim(2))
        val other = inspection.open("other")
        assertNull(target.claim(2))
        val selected = inspection.open("selected")
        inspection.close(other)
        val sample = requireNotNull(target.claim(2))
        assertNull(target.claim(2))
        inspection.close(selected)
        sample.unavailable()
        assertNull(inspection.reviews.value)

        inspection.open("selected")
        val later = requireNotNull(target.claim(2))
        target.finish()
        later.unavailable()
        assertNull(inspection.reviews.value?.snapshot)
    }
}
