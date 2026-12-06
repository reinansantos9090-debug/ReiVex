package com.reivex.browser.torrent

/** Only public references attested at new import. Old rows do not gain a receipt on load. */
internal class TorrentPublicReferenceReceipt private constructor(
    private val hashes: List<TorrentIdentity>,
) {
    val stored: String get() = PREFIX + hashes.joinToString("|", transform = TorrentIdentity::storedValue)

    companion object {
        private const val PREFIX = "public-torrent-v1|"
        internal const val MAX_ROWS = 200
        private const val MAX_RECEIPT_CHARS = 140
        private val currentJobId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

        fun fromImport(
            descriptor: ByteArray,
            native: Set<TorrentIdentity>,
            manualLocalImport: Boolean,
        ): TorrentPublicReferenceReceipt? {
            if (!manualLocalImport || TorrentPublicReferenceProof.verify(descriptor, native) == null) return null
            return TorrentPublicReferenceReceipt(native.sortedBy { it.algorithm })
        }

        fun restore(row: Any?, native: Set<TorrentIdentity>): TorrentPublicReferenceReceipt? {
            val receipt = decode(row as? String ?: return null) ?: return null
            return receipt.takeIf { it.hashes.toSet() == native }
        }

        private fun decode(token: String): TorrentPublicReferenceReceipt? {
            if (token.length > MAX_RECEIPT_CHARS || !token.startsWith(PREFIX)) return null
            val hashes = token.removePrefix(PREFIX).split('|', limit = 3).map {
                val parsed = TorrentIdentity.parse(it) ?: return null
                if (parsed.storedValue() != it) return null
                parsed
            }
            if (hashes.size !in 1..2 || hashes != hashes.distinctBy { it.algorithm }.sortedBy { it.algorithm }) return null
            return TorrentPublicReferenceReceipt(hashes)
        }

        /** Bounded and deterministic across Activity Result saved-state restoration. */
        fun freeze(selected: Map<String, String>): ArrayList<String>? {
            if (selected.size !in 1..MAX_ROWS) return null
            return ArrayList(selected.map { (id, receipt) ->
                if (!currentJobId.matches(id) || decode(receipt) == null) return null
                "$id|$receipt"
            })
        }

        fun thaw(raw: List<String>): Map<String, String>? {
            if (raw.size !in 1..MAX_ROWS) return null
            return buildMap {
                for (line in raw) {
                    if (line.length !in 38..(37 + MAX_RECEIPT_CHARS) || line[36] != '|') return null
                    val id = line.substring(0, 36)
                    val receipt = line.substring(37)
                    if (!currentJobId.matches(id) || decode(receipt) == null || put(id, receipt) != null) return null
                }
            }
        }

        fun export(
            selected: Map<String, String>,
            current: Map<String, TorrentPublicReferenceReceipt>,
        ): ByteArray? {
            if (selected.size !in 1..MAX_ROWS) return null
            val rows = selected.map { (id, expected) ->
                val receipt = current[id]?.takeIf { it.stored == expected } ?: return null
                receipt.hashes.joinToString(" ", transform = TorrentIdentity::storedValue)
            }.distinct().sorted()
            return buildString {
                appendLine("ReiVex-Public-Torrent-References/1")
                rows.forEach { appendLine(it) }
            }.encodeToByteArray().takeIf { it.size <= 24 * 1024 }
        }
    }
}
