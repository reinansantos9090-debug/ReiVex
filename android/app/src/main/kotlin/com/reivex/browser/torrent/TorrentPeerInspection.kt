package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.PeerInfo
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.swig.int_vector
import com.frostwire.jlibtorrent.swig.peer_info_vector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Foreground, read-only inspection; no native object or address escapes the runner. */
internal class TorrentPeerInspection {
    internal class Lease(val torrentId: String, val includePieceAvailability: Boolean)
    data class Review(
        val lease: Lease,
        val result: TorrentPeerDisplayPolicy.Result? = null,
        val availability: TorrentPieceAvailabilityPolicy.Snapshot? = null,
        val error: Boolean = false,
        val sampledAtNanos: Long? = null,
    )

    private val state = MutableStateFlow<Review?>(null)
    val reviews = state.asStateFlow()

    fun open(id: String, includePieceAvailability: Boolean = false): Lease =
        Lease(id, includePieceAvailability).also { state.value = Review(it) }

    fun close(lease: Lease) {
        state.update { if (it?.lease === lease) null else it }
    }

    // The runner owns the native status and keeps it alive only for this synchronous call.
    fun tick(id: String, handle: TorrentHandle, expectedPieces: Int, status: TorrentStatus) {
        val current = state.value ?: return
        if (current.lease.torrentId != id) return
        val now = System.nanoTime()
        if (current.sampledAtNanos?.let { now - it < 3_000_000_000L } == true) return
        val claimed = current.copy(sampledAtNanos = now)
        if (!state.compareAndSet(current, claimed)) return
        val sampled = try {
            if (!handle.isValid) null
            else if (claimed.lease.includePieceAvailability) {
                val connectedPeers = status.numPeers()
                val isSeeding = status.isSeeding
                val values = if (expectedPieces in 1..TorrentPieceAvailabilityPolicy.MAX_PIECES &&
                    connectedPeers > 0 && !isSeeding) readAvailabilityVector(handle, expectedPieces) else null
                claimed.copy(availability = TorrentPieceAvailabilityPolicy.aggregate(
                    expectedPieces, values, connectedPeers, isSeeding,
                ))
            } else {
                claimed.copy(result = readPeerDisplay(handle))
            }
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        state.compareAndSet(claimed, sampled ?: claimed.copy(result = null, availability = null, error = true))
    }
}

private fun readPeerDisplay(handle: TorrentHandle): TorrentPeerDisplayPolicy.Result {
    val vector = peer_info_vector()
    return try {
        handle.swig().get_peer_info(vector)
        val total = vector.size.coerceAtLeast(0)
        val rows = List(minOf(total, TorrentPeerDisplayPolicy.MAX_ROWS)) { index ->
            val peer = PeerInfo(vector[index])
            TorrentPeerDisplayPolicy.PeerSnapshot(peer.client(), peer.downSpeed(), peer.upSpeed(), peer.progress())
        }
        val projected = TorrentPeerDisplayPolicy.project(rows)
        projected.copy(omittedCount = total - projected.rows.size)
    } finally {
        vector.delete()
    }
}

/**
 * Called only by the runner's IO loop. The generated Java `pieceAvailability()` wrapper leaves its
 * temporary SWIG vector undisposed; own it here, copy at most the validated piece budget, and always
 * release the native vector.
 */
private fun readAvailabilityVector(handle: TorrentHandle, expectedPieces: Int): IntArray? {
    if (expectedPieces !in 1..TorrentPieceAvailabilityPolicy.MAX_PIECES) return null
    val vector = int_vector()
    return try {
        handle.swig().piece_availability(vector)
        if (vector.size != expectedPieces) null
        else IntArray(expectedPieces) { vector.get(it) }
    } catch (_: Exception) {
        null
    } catch (_: LinkageError) {
        null
    } finally {
        vector.delete()
    }
}
