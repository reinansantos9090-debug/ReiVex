package com.reivex.browser.torrent

internal object TorrentPieceGraphPolicy {
    const val MAX_BUCKETS = 48
    const val MAX_PIECES = 65_536

    data class Bucket(val total: Int, val verified: Int)

    sealed interface Snapshot {
        data object Unavailable : Snapshot
        data object TooLarge : Snapshot
        data class Measured(val buckets: List<Bucket>) : Snapshot {
            val total = buckets.sumOf { it.total }
            val verified = buckets.sumOf { it.verified }
        }
    }

    fun aggregate(expected: Int, reported: Int, hasPiece: (Int) -> Boolean): Snapshot {
        if (expected > MAX_PIECES) return Snapshot.TooLarge
        if (expected <= 0 || reported != expected) return Snapshot.Unavailable
        val count = minOf(expected, MAX_BUCKETS)
        return Snapshot.Measured(List(count) { bucket ->
            val start = bucket * expected / count
            val end = (bucket + 1) * expected / count
            var verified = 0
            for (index in start until end) if (hasPiece(index)) verified++
            Bucket(end - start, verified)
        })
    }
}
