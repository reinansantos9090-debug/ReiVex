package com.reivex.browser.torrent

import java.io.InputStream

/** Recognizes only ReiVex reference exports; this is not evidence that a torrent is public. */
internal object TorrentReferenceDraftPolicy {
    internal const val MAX_BYTES = 24 * 1024
    internal const val MAX_ROWS = 200
    private const val HEADER = "ReiVex-Public-Torrent-References/1"
    private val v1 = Regex("btih:([0-9a-f]{40})")
    private val v2 = Regex("btmh:([0-9a-f]{64})")

    class Row internal constructor(val text: String, val magnet: String)

    /** A byte beyond the limit proves overflow. Never interpret a truncated document. */
    fun read(input: InputStream, checkCancelled: () -> Unit): List<Row>? {
        val data = ByteArray(MAX_BYTES + 1)
        var length = 0
        while (length < data.size) {
            checkCancelled()
            val count = input.read(data, length, data.size - length)
            if (count < 0) break
            if (count == 0) {
                checkCancelled()
                val byte = input.read()
                if (byte < 0) break
                data[length++] = byte.toByte()
            } else {
                length += count
            }
        }
        checkCancelled()
        return if (length > MAX_BYTES) null else parse(data.copyOf(length))
    }

    fun parse(bytes: ByteArray): List<Row>? {
        if (bytes.size !in 1..MAX_BYTES ||
            bytes.any { it != 10.toByte() && it.toInt() !in 32..126 }
        ) return null
        val document = bytes.decodeToString()
        if (!document.startsWith("$HEADER\n") || !document.endsWith('\n')) return null
        val rows = document.removePrefix("$HEADER\n").dropLast(1).split('\n', limit = MAX_ROWS + 1)
        if (rows.size !in 1..MAX_ROWS) return null
        val seen = HashSet<String>()
        var last: String? = null
        return buildList {
            for (row in rows) {
                if (last?.let { row <= it } == true) return null
                last = row
                val tokens = row.split(' ', limit = 3)
                if (tokens.size !in 1..2) return null
                val firstV1 = v1.matchEntire(tokens.first())?.groupValues?.get(1)
                val lastV2 = v2.matchEntire(tokens.last())?.groupValues?.get(1)
                if (tokens.size == 2 && (firstV1 == null || lastV2 == null)) return null
                if (firstV1 == null && lastV2 == null) return null
                if (!tokens.all(seen::add)) return null
                val xt = buildList {
                    if (firstV1 != null) add("xt=urn:btih:$firstV1")
                    if (lastV2 != null) add("xt=urn:btmh:1220$lastV2")
                }
                add(Row(row, xt.joinToString("&", prefix = "magnet:?")))
            }
        }
    }
}
