package com.reivex.browser.downloads

import java.io.InputStream
import java.security.MessageDigest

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
