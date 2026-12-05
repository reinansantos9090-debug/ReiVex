package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPeerInspectionTest {
    @Test fun replacementReviewDoesNotLeakOrLoseItsLease() {
        val inspection = TorrentPeerInspection()
        val first = inspection.open("first")
        val second = inspection.open("second")
        inspection.close(first)
        assertSame(second, inspection.reviews.value?.lease)
        assertNull(inspection.reviews.value?.result)
        inspection.close(second)
        assertNull(inspection.reviews.value)
    }

    @Test fun availabilityRequiresItsOwnVisibleLeaseAndCannotOutliveAReplacement() {
        val inspection = TorrentPeerInspection()
        val availability = inspection.open("selected", includePieceAvailability = true)
        assertTrue(inspection.reviews.value?.lease?.includePieceAvailability == true)

        val peerList = inspection.open("selected")
        assertFalse(inspection.reviews.value?.lease?.includePieceAvailability == true)
        inspection.close(availability)
        assertSame(peerList, inspection.reviews.value?.lease)
    }

    @Test fun aClientLabelDoesNotExposeAddressLikeText() {
        val results = TorrentPeerDisplayPolicy.project(listOf(
            TorrentPeerDisplayPolicy.PeerSnapshot("peer 192.0.2.4", 6, 9, 0.5f),
            TorrentPeerDisplayPolicy.PeerSnapshot("fe80::1", 0, 0, null),
            TorrentPeerDisplayPolicy.PeerSnapshot("Transmission 4.0.5", 0, 0, null),
        ))
        assertEquals(listOf("Unknown client", "Unknown client", "Transmission 4.0.5"), results.rows.map { it.clientLabel })
    }
}
