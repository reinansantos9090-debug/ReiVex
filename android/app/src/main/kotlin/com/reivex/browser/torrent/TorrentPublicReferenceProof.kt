package com.reivex.browser.torrent

import java.security.MessageDigest

/**
 * Local evidence only: a canonical descriptor explicitly marks its own info dictionary
 * public, and the raw info hashes match every identity from the native parse of that
 * descriptor. This is not an assertion of authorization, content, peers or progress.
 * Neither the caller's bytes nor any descriptor fields are retained.
 */
internal class TorrentPublicReferenceProof private constructor(private val exact: Set<TorrentIdentity>) {
    fun matches(nativeIdentities: Set<TorrentIdentity>): Boolean = exact == nativeIdentities

    companion object {
        fun verify(descriptor: ByteArray, nativeIdentities: Set<TorrentIdentity>): TorrentPublicReferenceProof? {
            if (descriptor.size !in 1..MAX_TORRENT_METADATA_BYTES || nativeIdentities.size !in 1..2) return null
            return try {
                val snapshot = descriptor.copyOf()
                val info = CanonicalDescriptor(snapshot).parse()
                val identities = buildSet {
                    if (info.hasV1) add(hash(snapshot, info, "btih", "SHA-1"))
                    if (info.hasV2) add(hash(snapshot, info, "btmh", "SHA-256"))
                }
                if (identities.isEmpty() || identities != nativeIdentities) null
                else TorrentPublicReferenceProof(identities)
            } catch (_: InvalidDescriptor) {
                null
            }
        }

        private fun hash(bytes: ByteArray, info: Info, algorithm: String, digest: String): TorrentIdentity {
            val value = MessageDigest.getInstance(digest).apply {
                update(bytes, info.start, info.end - info.start)
            }.digest()
            val hex = buildString(value.size * 2) {
                for (byte in value) {
                    val n = byte.toInt() and 0xff
                    append(HEX[n ushr 4])
                    append(HEX[n and 0x0f])
                }
            }
            return TorrentIdentity(algorithm, hex)
        }

        private const val HEX = "0123456789abcdef"
    }
}

private data class Info(val start: Int, val end: Int, val hasV1: Boolean, val hasV2: Boolean)
private data class Slice(val start: Int, val length: Int)
private class InvalidDescriptor : RuntimeException(null, null, false, false)

private class CanonicalDescriptor(private val bytes: ByteArray) {
    private var offset = 0
    private var tokens = 0

    fun parse(): Info {
        var info: Info? = null
        dictionary(0) { key ->
            if (key.matches("info")) info = parseInfo() else value(1)
        }
        if (offset != bytes.size) reject()
        return info ?: reject()
    }

    private fun parseInfo(): Info {
        val start = offset
        var explicitlyPublic = false
        var version2 = false
        var fileTree = false
        var pieces = false
        var length = false
        var files = false
        var name = false
        var pieceLength = false
        dictionary(1) { key ->
            when {
                key.matches("private") -> {
                    if (integer() != 0L) reject()
                    explicitlyPublic = true
                }
                key.matches("meta version") -> {
                    if (integer() != 2L) reject()
                    version2 = true
                }
                key.matches("file tree") -> {
                    dictionary(2) { value(3) }
                    fileTree = true
                }
                key.matches("pieces") -> {
                    val size = string().length
                    if (size <= 0 || size % 20 != 0) reject()
                    pieces = true
                }
                key.matches("length") -> {
                    if (integer() < 0L) reject()
                    length = true
                }
                key.matches("files") -> {
                    list(2)
                    files = true
                }
                key.matches("name") -> name = string().length > 0
                key.matches("piece length") -> pieceLength = integer() > 0L
                else -> value(2)
            }
        }
        if (!explicitlyPublic || !name || !pieceLength || (version2 != fileTree)) reject()
        if (pieces != (length xor files) || length && files) reject()
        if (!pieces && !version2) reject()
        return Info(start, offset, pieces, version2)
    }

    private fun value(depth: Int) {
        bound(depth)
        when (peek()) {
            'd'.code -> dictionary(depth) { value(depth + 1) }
            'l'.code -> list(depth)
            'i'.code -> integer()
            in '0'.code..'9'.code -> string()
            else -> reject()
        }
    }

    private fun dictionary(depth: Int, visit: (Slice) -> Unit) {
        bound(depth)
        consume('d')
        var previous: Slice? = null
        while (peek() != 'e'.code) {
            val key = string()
            if (previous?.let { compare(it, key) >= 0 } == true) reject()
            previous = key
            visit(key)
        }
        consume('e')
    }

    private fun list(depth: Int) {
        bound(depth)
        consume('l')
        while (peek() != 'e'.code) value(depth + 1)
        consume('e')
    }

    private fun integer(): Long {
        token()
        consume('i')
        val start = offset
        val negative = peek() == '-'.code
        if (negative) offset++
        val first = peek()
        if (first !in '0'.code..'9'.code) reject()
        if (first == '0'.code && (negative || peek(1) != 'e'.code)) reject()
        val digits = offset
        while (peek() in '0'.code..'9'.code) {
            offset++
            if (offset - digits > 19) reject()
        }
        val n = bytes.decodeToString(start, offset).toLongOrNull() ?: reject()
        consume('e')
        return n
    }

    private fun string(): Slice {
        token()
        val first = peek()
        if (first !in '0'.code..'9'.code || first == '0'.code && peek(1) != ':'.code) reject()
        var length = 0
        while (peek() in '0'.code..'9'.code) {
            val digit = peek() - '0'.code
            if (length > (bytes.size - digit) / 10) reject()
            length = length * 10 + digit
            offset++
        }
        consume(':')
        if (length > bytes.size - offset) reject()
        return Slice(offset, length).also { offset += length }
    }

    private fun Slice.matches(key: String): Boolean =
        length == key.length && key.indices.all { bytes[start + it].toInt() == key[it].code }

    private fun compare(a: Slice, b: Slice): Int {
        for (i in 0 until minOf(a.length, b.length)) {
            val diff = (bytes[a.start + i].toInt() and 255) - (bytes[b.start + i].toInt() and 255)
            if (diff != 0) return diff
        }
        return a.length - b.length
    }

    private fun peek(delta: Int = 0): Int = bytes.getOrNull(offset + delta)?.toInt()?.and(255) ?: -1
    private fun consume(expected: Char) {
        if (peek() != expected.code) reject()
        offset++
    }

    private fun token() {
        if (++tokens > 65_536) reject()
    }

    private fun bound(depth: Int) {
        if (depth > 48) reject()
        token()
    }

    private fun reject(): Nothing = throw InvalidDescriptor()
}
