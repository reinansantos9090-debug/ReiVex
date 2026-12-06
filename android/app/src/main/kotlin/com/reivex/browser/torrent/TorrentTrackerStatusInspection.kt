package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.swig.announce_infohash
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class TorrentTrackerStatus(val label: String) {
    UNKNOWN("Sem resposta observada"),
    PREVIOUS_REPLY("Já respondeu"),
    UPDATING("Aguardando resposta"),
    REPORTED_FAILURE("Falha na comunicação anterior"),
    UPDATING_WITH_FAILURE("Nova tentativa após falha"),
}

internal fun torrentTrackerStatus(previousReply: Boolean, updating: Boolean, failure: Boolean): TorrentTrackerStatus = when {
    updating && failure -> TorrentTrackerStatus.UPDATING_WITH_FAILURE
    failure -> TorrentTrackerStatus.REPORTED_FAILURE
    updating -> TorrentTrackerStatus.UPDATING
    previousReply -> TorrentTrackerStatus.PREVIOUS_REPLY
    else -> TorrentTrackerStatus.UNKNOWN
}

internal data class TorrentTrackerStatusRow(
    val ordinal: Int,
    val association: String?,
    val previousReply: Boolean,
    val status: TorrentTrackerStatus,
    val endpointsTruncated: Boolean,
) {
    // Even the in-memory digest is only a lookup key, not a diagnostic identifier.
    override fun toString(): String = "TorrentTrackerStatusRow(ordinal=$ordinal, status=$status)"
}

internal data class TorrentTrackerStatusSnapshot(val rows: List<TorrentTrackerStatusRow>, val omittedCount: Int)

/** Passive, bounded reads of the verified runner's native state. Nothing is persisted. */
internal class TorrentTrackerStatusInspection(private val clockNanos: () -> Long = System::nanoTime) {
    internal class Lease(val torrentId: String) {
        private val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }

        /** Exact join to a local metadata row without storing its URL in the snapshot. */
        fun keyFor(url: String): String? {
            if (url.isEmpty() || url.length > 2_048) return null
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(salt, "HmacSHA256"))
            val digest = mac.doFinal(url.toByteArray(Charsets.UTF_8))
            return buildString(32) {
                val hex = "0123456789abcdef"
                for (index in 0 until 16) {
                    val byte = digest[index].toInt() and 0xff
                    append(hex[byte ushr 4]); append(hex[byte and 15])
                }
            }
        }

        internal fun row(
            url: String, ordinal: Int, previousReply: Boolean, updating: Boolean, failure: Boolean,
            endpointsTruncated: Boolean,
        ) = TorrentTrackerStatusRow(ordinal, keyFor(url), previousReply,
            torrentTrackerStatus(previousReply, updating, failure), endpointsTruncated)
    }

    data class Review(
        val lease: Lease,
        private val snapshot: TorrentTrackerStatusSnapshot? = null,
        val sampledAtNanos: Long? = null,
        val unavailable: Boolean = false,
        val inactive: Boolean = false,
        internal val attemptedAtNanos: Long? = null,
        internal val inFlight: Boolean = false,
    ) {
        fun currentSnapshot(nowNanos: Long = System.nanoTime()): TorrentTrackerStatusSnapshot? =
            snapshot?.takeIf { sampledAtNanos?.let { nowNanos - it in 0L until FRESH_NANOS } == true }
    }

    private val state = MutableStateFlow<Review?>(null)
    val reviews = state.asStateFlow()

    fun open(id: String): Lease = Lease(id).also { state.value = Review(it) }

    fun close(lease: Lease) {
        state.update { if (it?.lease === lease) null else it }
    }

    /** Invalidate a stale native snapshot when the serialized runner exits. */
    fun clear(id: String) {
        state.update { if (it != null && it.lease.torrentId == id) Review(it.lease, inactive = true) else it }
    }

    fun activate(id: String) {
        state.update {
            if (it != null && it.lease.torrentId == id && it.inactive) Review(it.lease) else it
        }
    }

    fun tick(id: String, handle: TorrentHandle) {
        sample(id) { if (handle.isValid) readTrackerStatus(handle, it) else null }
    }

    internal fun sample(id: String, reader: (Lease) -> TorrentTrackerStatusSnapshot?) {
        val current = state.value ?: return
        if (current.lease.torrentId != id || current.inactive || current.inFlight) return
        val now = clockNanos()
        if (current.attemptedAtNanos?.let { now - it in 0L until SAMPLE_NANOS } == true) return
        val claimed = current.copy(attemptedAtNanos = now, inFlight = true)
        if (!state.compareAndSet(current, claimed)) return
        val next = try { reader(claimed.lease) }
        catch (_: Exception) { null }
        catch (_: LinkageError) { null }
        state.compareAndSet(claimed, claimed.copy(snapshot = next, sampledAtNanos = next?.let { clockNanos() },
            unavailable = next == null, inFlight = false))
    }

    private companion object {
        const val SAMPLE_NANOS = 3_000_000_000L
        const val FRESH_NANOS = 7_000_000_000L
    }
}

private const val MAX_TRACKERS = 32
private const val MAX_ENDPOINTS_PER_TRACKER = 4

private fun readTrackerStatus(handle: TorrentHandle, lease: TorrentTrackerStatusInspection.Lease): TorrentTrackerStatusSnapshot {
    val native = handle.swig()
    val hashes = native.info_hashes()
    val (v1, v2) = try { hashes.has_v1() to hashes.has_v2() } finally { hashes.delete() }
    val entries = native.trackers()
    return try {
        val total = entries.size.coerceAtLeast(0)
        val rows = List(minOf(total, MAX_TRACKERS)) { index ->
            val entry = entries[index]
            val endpoints = entry.getEndpoints()
            val count = endpoints?.size?.coerceAtLeast(0) ?: 0
            var updating = false
            var failure = false
            fun merge(info: announce_infohash) {
                try {
                    updating = updating || info.getUpdating()
                    failure = failure || info.getFails() != 0.toShort() || (info.getLast_error()?.value() ?: 0) != 0
                } finally {
                    info.delete()
                }
            }
            if (endpoints != null) for (i in 0 until minOf(count, MAX_ENDPOINTS_PER_TRACKER)) {
                val endpoint = endpoints[i]
                if (!endpoint.getEnabled()) continue
                if (v1) merge(endpoint.get_infohash_v1())
                if (v2) merge(endpoint.get_infohash_v2())
            }
            lease.row(entry.getUrl().orEmpty(), index + 1, entry.getVerified(), updating, failure,
                count > MAX_ENDPOINTS_PER_TRACKER)
        }
        TorrentTrackerStatusSnapshot(rows, total - rows.size)
    } finally {
        entries.delete()
    }
}
