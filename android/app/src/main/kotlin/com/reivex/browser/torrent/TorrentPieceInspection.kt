package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentStatus
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The foreground panel owns the lease. Only a detached piece snapshot reaches the worker. */
internal class TorrentPieceInspection {
    class Lease(val torrentId: String)

    data class Review(
        val lease: Lease,
        val snapshot: TorrentPieceGraphPolicy.Snapshot? = null,
        val sampledAtNanos: Long? = null,
        val source: Target? = null,
    )

    private val state = MutableStateFlow<Review?>(null)
    val reviews = state.asStateFlow()
    private val worker = CoroutineScope(Dispatchers.Default)
    private val reading = AtomicBoolean()

    fun open(id: String): Lease = Lease(id).also { state.value = Review(it) }

    fun close(lease: Lease) {
        state.update { if (it?.lease === lease) null else it }
    }

    fun target(id: String) = Target(id)

    inner class Target internal constructor(private val id: String) {
        fun claim(expected: Int): Sample? {
            val review = state.value ?: return null
            if (review.lease.torrentId != id || reading.get()) return null
            val now = System.nanoTime()
            if (review.source === this && review.sampledAtNanos?.let { now - it < 3_000_000_000L } == true)
                return null
            val claimed = review.copy(source = this, sampledAtNanos = now)
            if (!state.compareAndSet(review, claimed)) return null
            val sample = Sample(claimed, expected)
            return when {
                expected > TorrentPieceGraphPolicy.MAX_PIECES -> {
                    sample.publish(TorrentPieceGraphPolicy.Snapshot.TooLarge)
                    null
                }
                expected <= 0 -> {
                    sample.unavailable()
                    null
                }
                else -> sample
            }
        }

        fun finish() {
            state.update { if (it?.source === this) Review(it.lease) else it }
        }
    }

    inner class Sample internal constructor(private val claim: Review, private val expected: Int) {
        fun publish(result: TorrentPieceGraphPolicy.Snapshot) {
            state.compareAndSet(claim, claim.copy(snapshot = result))
        }

        fun unavailable() = publish(TorrentPieceGraphPolicy.Snapshot.Unavailable)

        fun capture(status: TorrentStatus) {
            if (state.value !== claim || !reading.compareAndSet(false, true)) return
            // get_pieces returns an owned copy, independent of the status and handle.
            val pieces = try {
                if (status.canReportVerifiedPieces()) status.swig().get_pieces() else null
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
            if (pieces == null) {
                reading.set(false)
                unavailable()
                return
            }
            worker.launch {
                try {
                    if (state.value === claim) {
                        publish(TorrentPieceGraphPolicy.aggregate(expected, pieces.size(), pieces::get_bit))
                    }
                } catch (_: Exception) {
                    unavailable()
                } catch (_: LinkageError) {
                    unavailable()
                } finally {
                    try { pieces.delete() } finally { reading.set(false) }
                }
            }
        }
    }
}

private fun TorrentStatus.canReportVerifiedPieces(): Boolean {
    if (!hasMetadata() || state() !in setOf(
            TorrentStatus.State.DOWNLOADING, TorrentStatus.State.FINISHED, TorrentStatus.State.SEEDING,
        )) return false
    // Seed mode can mark pieces as present before libtorrent has verified their hashes.
    val seedMode = (flags() ?: return false).and_(TorrentFlags.SEED_MODE)
    return try { !seedMode.nonZero() } finally { seedMode.delete() }
}
