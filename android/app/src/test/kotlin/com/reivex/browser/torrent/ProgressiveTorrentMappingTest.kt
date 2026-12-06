package com.reivex.browser.torrent

import com.reivex.browser.downloads.ProgressiveByteRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressiveTorrentMappingTest {
    @Test fun verifiedPiecesBecomeOnlyTheirMemberLocalIntervals() {
        val member = TorrentMember("video.mp4", length = 12L, index = 3, fileOffset = 4L)

        val ranges = ProgressiveTorrentMapping.verifiedRanges(member, pieceLength = 8L, pieceCount = 4) {
            it == 1 || it == 2
        }

        assertEquals(listOf(ProgressiveByteRange(4L, 12L)), ranges)
    }

    @Test fun partialSharedPieceAndGapsStayUnavailableAndSeekMapsToVerifiedPiece() {
        val member = TorrentMember("video.mp4", length = 20L, index = 1, fileOffset = 4L)

        val ranges = ProgressiveTorrentMapping.verifiedRanges(member, pieceLength = 8L, pieceCount = 4) {
            it == 0 || it == 2
        }
        val seekPieces = ProgressiveTorrentMapping.piecesFor(
            member, ProgressiveByteRange(12L, 16L), pieceLength = 8L, pieceCount = 4,
        )

        assertEquals(listOf(ProgressiveByteRange(0L, 4L), ProgressiveByteRange(12L, 20L)), ranges)
        assertEquals(2..2, seekPieces)
    }

    @Test fun zeroLengthAndOutOfBoundsMembersDoNotCreateReadablePieces() {
        val empty = TorrentMember("empty.mp4", length = 0L, index = 0, fileOffset = 0L)
        assertTrue(ProgressiveTorrentMapping.verifiedRanges(empty, 8L, 1) { true }.isEmpty())

        val member = TorrentMember("video.mp4", length = 4L, index = 2, fileOffset = 16L)
        assertTrue(ProgressiveTorrentMapping.verifiedRanges(member, 8L, 2) { true }.isEmpty())
        assertTrue(ProgressiveTorrentMapping.piecesFor(member, ProgressiveByteRange(0L, 4L), 8L, 2).isEmpty())
    }
}
