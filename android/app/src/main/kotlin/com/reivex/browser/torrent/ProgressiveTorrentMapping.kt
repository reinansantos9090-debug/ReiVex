package com.reivex.browser.torrent

import com.reivex.browser.downloads.ProgressiveByteRange
import com.reivex.browser.downloads.ProgressiveRangeSet

internal data class TorrentFileAvailability(
    val member: TorrentMember,
    val ranges: List<ProgressiveByteRange>,
)

internal data class TorrentUrgentRange(
    val fileIndex: Int,
    val range: ProgressiveByteRange,
)

/** Maps only libtorrent-verified pieces into a member's local byte coordinates. */
internal object ProgressiveTorrentMapping {
    fun verifiedRanges(
        member: TorrentMember,
        pieceLength: Long,
        pieceCount: Int,
        isVerified: (Int) -> Boolean,
    ): List<ProgressiveByteRange> {
        require(pieceLength > 0L && pieceCount >= 0 && member.fileOffset >= 0L && member.length >= 0L)
        if (member.length == 0L) return emptyList()
        val fileEnd = safeAdd(member.fileOffset, member.length)
        val first = (member.fileOffset / pieceLength).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val last = ((fileEnd - 1L) / pieceLength).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        var result = ProgressiveRangeSet()
        for (piece in first..last) {
            if (piece >= pieceCount || !isVerified(piece)) continue
            val globalStart = maxOf(member.fileOffset, safeMultiply(piece.toLong(), pieceLength))
            val globalEnd = minOf(fileEnd, safeMultiply(piece.toLong() + 1L, pieceLength))
            if (globalStart < globalEnd) {
                result = result.add(ProgressiveByteRange(globalStart - member.fileOffset, globalEnd - member.fileOffset))
            }
        }
        return result.ranges
    }

    fun piecesFor(
        member: TorrentMember,
        localRange: ProgressiveByteRange,
        pieceLength: Long,
        pieceCount: Int,
    ): IntRange {
        require(pieceLength > 0L && pieceCount >= 0 && member.fileOffset >= 0L)
        require(localRange.endExclusive <= member.length)
        val globalStart = safeAdd(member.fileOffset, localRange.start)
        val globalEnd = safeAdd(member.fileOffset, localRange.endExclusive)
        val first = (globalStart / pieceLength).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val last = ((globalEnd - 1L) / pieceLength).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return first..last.coerceAtMost(pieceCount - 1)
    }

    private fun safeAdd(left: Long, right: Long): Long {
        require(left <= Long.MAX_VALUE - right)
        return left + right
    }

    private fun safeMultiply(left: Long, right: Long): Long =
        if (left > Long.MAX_VALUE / right) Long.MAX_VALUE else left * right
}
