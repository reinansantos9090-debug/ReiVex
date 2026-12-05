package com.reivex.browser.torrent

/** Bounded display projection for one explicitly opened torrent's transient peerInfo() snapshot. */
internal object TorrentPeerDisplayPolicy {
    const val MAX_ROWS = 100
    const val MAX_CLIENT_LABEL_CHARS = 96

    /** Values copied only from the live jlibtorrent PeerInfo object; IP and peer IDs are absent. */
    data class PeerSnapshot(
        val client: String?,
        val downloadBytesPerSecond: Int?,
        val uploadBytesPerSecond: Int?,
        val progress: Float?,
    )

    data class Row(
        val clientLabel: String,
        val downloadBytesPerSecond: Int?,
        val uploadBytesPerSecond: Int?,
        /** Fraction completed when the native API supplied a finite value in [0, 1]. */
        val progress: Float?,
    )

    data class Result(val rows: List<Row>, val omittedCount: Int)

    /** Null/missing snapshots produce an empty view; this method never performs discovery. */
    fun project(peers: List<PeerSnapshot>?): Result {
        if (peers.isNullOrEmpty()) return Result(emptyList(), 0)
        val rows = peers.asSequence().take(MAX_ROWS).mapNotNull(::row).toList()
        return Result(rows, (peers.size - rows.size).coerceAtLeast(0))
    }

    private fun row(peer: PeerSnapshot): Row? {
        val label = normalizeLabel(peer.client) ?: "Unknown client"
        return Row(
            clientLabel = label,
            downloadBytesPerSecond = peer.downloadBytesPerSecond?.takeIf { it >= 0 },
            uploadBytesPerSecond = peer.uploadBytesPerSecond?.takeIf { it >= 0 },
            progress = peer.progress?.takeIf { it.isFinite() && it in 0f..1f },
        )
    }

    private val ADDRESS_IN_NAME = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")

    private fun normalizeLabel(value: String?): String? {
        if (value.isNullOrBlank() || value.length > 512 || ':' in value || '.' in value && ADDRESS_IN_NAME.containsMatchIn(value)) return null
        val normalized = buildString(minOf(value.length, MAX_CLIENT_LABEL_CHARS)) {
            var pendingSpace = false
            for (char in value) {
                if (char.isWhitespace() || char.isISOControl() || Character.getType(char) == Character.FORMAT.toInt()) {
                    pendingSpace = isNotEmpty()
                } else {
                    if (pendingSpace && length < MAX_CLIENT_LABEL_CHARS) append(' ')
                    pendingSpace = false
                    if (length < MAX_CLIENT_LABEL_CHARS) append(char) else break
                }
            }
        }.trim()
        return normalized.takeIf { it.isNotEmpty() }?.take(MAX_CLIENT_LABEL_CHARS)
    }
}
