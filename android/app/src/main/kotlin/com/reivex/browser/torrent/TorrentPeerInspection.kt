package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.PeerInfo
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.swig.peer_info_vector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Foreground, read-only inspection; no native object or address escapes the runner. */
internal class TorrentPeerInspection {
    internal class Lease(val torrentId: String)
    data class Review(
        val lease: Lease,
        val result: TorrentPeerDisplayPolicy.Result? = null,
        val error: Boolean = false,
        val sampledAtNanos: Long? = null,
    )

    private val state = MutableStateFlow<Review?>(null)
    val reviews = state.asStateFlow()

    fun open(id: String): Lease = Lease(id).also { state.value = Review(it) }

    fun close(lease: Lease) {
        state.update { if (it?.lease === lease) null else it }
    }

    fun tick(id: String, handle: TorrentHandle) {
        val current = state.value ?: return
        if (current.lease.torrentId != id) return
        val now = System.nanoTime()
        if (current.sampledAtNanos?.let { now - it < 3_000_000_000L } == true) return
        val claimed = current.copy(sampledAtNanos = now)
        if (!state.compareAndSet(current, claimed)) return
        val result = try {
            readPeerDisplay(handle)
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
        state.compareAndSet(claimed, claimed.copy(result = result, error = result == null))
    }
}

private fun readPeerDisplay(handle: TorrentHandle): TorrentPeerDisplayPolicy.Result? {
    if (!handle.isValid) return null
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
