package com.reivex.browser.downloads

import java.io.InputStream
import java.security.MessageDigest
import org.json.JSONObject

internal const val METALINK_PIECE_REFERENCE = "metalinkPieceReference"

/** Optional Metalink v4 metadata. This does not authenticate a manifest. */
internal class MetalinkPieceTable private constructor(
    val fileSize: Long,
    val pieceLength: Long,
    val algorithm: String,
    private val digests: List<ByteArray>,
) {
    val pieceCount: Int get() = digests.size

    fun rangeFor(index: Int): LongRange? {
        if (index !in digests.indices) return null
        val start = index * pieceLength
        return start until minOf(start + pieceLength, fileSize)
    }

    /** The caller owns the stream; it must end at the piece boundary. */
    fun matchesPiece(index: Int, input: InputStream, checkActive: () -> Unit = {}): Boolean {
        val range = rangeFor(index) ?: return false
        var remaining = range.last - range.first + 1
        val digest = MessageDigest.getInstance(algorithm)
        val buffer = ByteArray(minOf(remaining, 64L * 1024).toInt())
        while (remaining > 0L) {
            checkActive()
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (count < 0) return false
            if (count > 0) {
                digest.update(buffer, 0, count)
                remaining -= count
            } else {
                checkActive()
                val next = input.read()
                if (next < 0) return false
                digest.update(next.toByte())
                remaining--
            }
        }
        checkActive()
        if (input.read() != -1) return false
        checkActive()
        return MessageDigest.isEqual(digest.digest(), digests[index])
    }

    internal fun packedHex(): String = buildString(digests.size * digests[0].size * 2) {
        val alphabet = "0123456789abcdef"
        for (digest in digests) for (byte in digest) {
            val unsigned = byte.toInt() and 0xff
            append(alphabet[unsigned ushr 4])
            append(alphabet[unsigned and 0x0f])
        }
    }

    companion object {
        const val MAX_PIECE_BYTES = 64L * 1024 * 1024
        const val MAX_PIECES = 2048

        fun create(fileSize: Long, pieceLength: Long, algorithm: String, expected: List<String>): MetalinkPieceTable? {
            if (fileSize <= 0L || pieceLength !in 1L..MAX_PIECE_BYTES || expected.size !in 1..MAX_PIECES ||
                (fileSize - 1) / pieceLength + 1 != expected.size.toLong()
            ) return null
            val canonical = when (algorithm.trim().lowercase()) {
                "sha-256", "sha256" -> "SHA-256"
                "sha-512", "sha512" -> "SHA-512"
                else -> return null
            }
            val digests = expected.map { raw ->
                val hex = normalizeExpectedDownloadDigest(raw, canonical) ?: return null
                ByteArray(hex.length / 2) { index ->
                    ((hex[2 * index].digitToInt(16) shl 4) or hex[2 * index + 1].digitToInt(16)).toByte()
                }
            }
            return MetalinkPieceTable(fileSize, pieceLength, canonical, digests)
        }
    }
}

/** A reviewed table bound to the exact declared size and independently verified full-file reference. */
internal class MetalinkPieceReference private constructor(
    val table: MetalinkPieceTable,
    private val fullAlgorithm: String,
    private val fullHash: String,
) {
    fun matches(fileSize: Long?, algorithm: String, expectedHash: String): Boolean =
        fileSize == table.fileSize && canonicalDownloadHashAlgorithm(algorithm) == fullAlgorithm &&
            normalizeExpectedDownloadDigest(expectedHash, fullAlgorithm) == fullHash

    /** Only write this snapshot inside the encrypted request, never to the download row itself. */
    fun encode(): JSONObject = JSONObject()
        .put("version", 1)
        .put("size", table.fileSize)
        .put("pieceLength", table.pieceLength)
        .put("pieceAlgorithm", table.algorithm)
        .put("pieceDigests", table.packedHex())
        .put("fullAlgorithm", fullAlgorithm)
        .put("fullHash", fullHash)

    companion object {
        fun bind(
            table: MetalinkPieceTable, fileSize: Long, algorithm: String, expectedHash: String,
        ): MetalinkPieceReference? {
            if (table.fileSize != fileSize || !strongMetalinkHash(algorithm)) return null
            val canonical = canonicalDownloadHashAlgorithm(algorithm) ?: return null
            val normalized = normalizeExpectedDownloadDigest(expectedHash, canonical) ?: return null
            return MetalinkPieceReference(table, canonical, normalized)
        }

        /** Old requests and damaged or incompatible metadata simply have no verified piece reference. */
        fun decode(
            snapshot: JSONObject?, fileSize: Long?, algorithm: String, expectedHash: String,
        ): MetalinkPieceReference? {
            if (snapshot == null || snapshot.integer("version") != 1L) return null
            val size = snapshot.integer("size")?.takeIf { it > 0 && it == fileSize } ?: return null
            val length = snapshot.integer("pieceLength")?.takeIf { it in 1..MetalinkPieceTable.MAX_PIECE_BYTES }
                ?: return null
            val count = (size - 1) / length + 1
            if (count !in 1..MetalinkPieceTable.MAX_PIECES.toLong()) return null
            val pieceAlgorithm = snapshot.opt("pieceAlgorithm") as? String ?: return null
            val width = when (pieceAlgorithm) {
                "SHA-256" -> 64
                "SHA-512" -> 128
                else -> return null
            }
            val savedFullAlgorithm = snapshot.opt("fullAlgorithm") as? String ?: return null
            if (!strongMetalinkHash(savedFullAlgorithm) ||
                savedFullAlgorithm != canonicalDownloadHashAlgorithm(algorithm)
            ) return null
            val savedFullHash = snapshot.opt("fullHash") as? String ?: return null
            if (savedFullHash != normalizeExpectedDownloadDigest(expectedHash, savedFullAlgorithm)) return null
            val packed = snapshot.opt("pieceDigests") as? String ?: return null
            if (packed.length != count.toInt() * width || packed.any { it !in '0'..'9' && it !in 'a'..'f' }) {
                return null
            }
            val table = MetalinkPieceTable.create(size, length, pieceAlgorithm, packed.chunked(width)) ?: return null
            return bind(table, size, savedFullAlgorithm, savedFullHash)
        }

        private fun JSONObject.integer(name: String): Long? = when (val value = opt(name)) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
    }
}
