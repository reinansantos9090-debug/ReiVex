package com.reivex.browser.torrent

/** Projection of libtorrent's current piece_availability() snapshot. This is connected-peer data only. */
internal object TorrentPieceAvailabilityPolicy {
    const val MAX_PIECES = TorrentPieceGraphPolicy.MAX_PIECES
    const val MAX_BUCKETS = TorrentPieceGraphPolicy.MAX_BUCKETS

    data class Bucket(
        val totalPieces: Int,
        val piecesAdvertised: Int,
        val minPeerCopies: Int,
        val maxPeerCopies: Int,
    )

    sealed interface Snapshot {
        data object Unavailable : Snapshot
        data object TooLarge : Snapshot
        data class Measured(val connectedPeers: Int, val buckets: List<Bucket>) : Snapshot {
            val totalPieces: Int = buckets.sumOf { it.totalPieces }
            val piecesAdvertised: Int = buckets.sumOf { it.piecesAdvertised }
            val maxPeerCopies: Int = buckets.maxOfOrNull { it.maxPeerCopies } ?: 0
        }
    }

    /**
     * `availability[piece]` is the number of currently connected peers advertising that piece.
     * It is not a swarm-wide estimate. Missing, malformed, seeding, or peerless samples are unknown,
     * never a fabricated all-zero result.
     */
    fun aggregate(
        expectedPieces: Int,
        availability: IntArray?,
        connectedPeers: Int,
        isSeeding: Boolean,
    ): Snapshot {
        if (expectedPieces > MAX_PIECES) return Snapshot.TooLarge
        if (expectedPieces <= 0 || availability == null || availability.size != expectedPieces ||
            connectedPeers <= 0 || isSeeding || availability.any { it < 0 || it > connectedPeers }
        ) return Snapshot.Unavailable

        val bucketCount = minOf(expectedPieces, MAX_BUCKETS)
        return Snapshot.Measured(
            connectedPeers,
            List(bucketCount) { bucketIndex ->
                val start = bucketIndex * expectedPieces / bucketCount
                val end = (bucketIndex + 1) * expectedPieces / bucketCount
                var advertised = 0
                var minCopies = Int.MAX_VALUE
                var maxCopies = 0
                for (piece in start until end) {
                    val copies = availability[piece]
                    if (copies > 0) advertised++
                    minCopies = minOf(minCopies, copies)
                    maxCopies = maxOf(maxCopies, copies)
                }
                Bucket(end - start, advertised, minCopies, maxCopies)
            },
        )
    }
}
