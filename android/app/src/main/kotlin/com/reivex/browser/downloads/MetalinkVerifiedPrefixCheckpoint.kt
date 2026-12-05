package com.reivex.browser.downloads

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * A bound checkpoint codec, not a file operation. A persisted row only identifies a candidate
 * prefix. After a crash, the caller must rehash that prefix from the same owned, exclusively
 * held destination it will continue writing. Whole-file verification is still required.
 */
internal class MetalinkVerifiedPrefixCheckpoint private constructor(
    private val generation: Long,
    private val table: MetalinkPieceTable,
    private val fingerprint: String,
) {
    enum class Rejection {
        MISSING, MALFORMED, STALE_GENERATION, REFERENCE_MISMATCH,
        SHORT_DESTINATION, UNEXPLAINED_SUFFIX, SHORT_PREFIX, PIECE_MISMATCH, READ_FAILURE,
    }

    sealed interface Inspection {
        data class Rejected(val reason: Rejection) : Inspection
        data class Candidate(val committedPieces: Int, val committedBytes: Long) : Inspection
    }

    sealed interface VerifiedPrefix {
        val committedPieces: Int
        val committedBytes: Long
    }

    private class TrustedPrefix(
        val owner: MetalinkVerifiedPrefixCheckpoint,
        override val committedPieces: Int,
        override val committedBytes: Long,
    ) : VerifiedPrefix

    sealed interface Recovery {
        data class Rejected(val reason: Rejection) : Recovery

        /** A suffix is only reported, never read or changed. It is at most the next pending piece. */
        data class Verified(val prefix: VerifiedPrefix, val uncommittedSuffix: LongRange?) : Recovery
    }

    /** Strict storage form: v1:generation:referenceFingerprint:fileSize:committedPieces. */
    fun encode(prefix: VerifiedPrefix): String? {
        if (prefix !is TrustedPrefix || prefix.owner !== this) return null
        return "v1:$generation:$fingerprint:${table.fileSize}:${prefix.committedPieces}"
    }

    fun inspect(record: String?): Inspection {
        if (record == null) return Inspection.Rejected(Rejection.MISSING)
        val malformed = Inspection.Rejected(Rejection.MALFORMED)
        if (record.length !in 1..MAX_RECORD_LENGTH) return malformed
        val parts = record.split(':', limit = 6)
        if (parts.size != 5 || parts[0] != "v1") return malformed
        val savedGeneration = parts[1].canonicalDecimal(allowZero = true) ?: return malformed
        val savedFingerprint = parts[2].takeIf { it.length == FINGERPRINT_LENGTH &&
            it.all { char -> char in '0'..'9' || char in 'a'..'f' } } ?: return malformed
        val savedSize = parts[3].canonicalDecimal(allowZero = false)?.takeIf { it <= MAX_FILE_SIZE }
            ?: return malformed
        val count = parts[4].canonicalDecimal(allowZero = true)
            ?.takeIf { it <= MetalinkPieceTable.MAX_PIECES }?.toInt() ?: return malformed
        if (savedGeneration != generation) return Inspection.Rejected(Rejection.STALE_GENERATION)
        if (savedSize != table.fileSize || savedFingerprint != fingerprint) {
            return Inspection.Rejected(Rejection.REFERENCE_MISMATCH)
        }
        val boundary = committedBytes(count) ?: return malformed
        return Inspection.Candidate(count, boundary)
    }

    /** For a newly created or independently confirmed empty, exclusively owned destination only. */
    fun emptyPrefix(actualLength: Long): VerifiedPrefix? =
        if (actualLength == 0L) TrustedPrefix(this, 0, 0L) else null

    /**
     * Call only after staging and verifying the specified piece against this binding's table,
     * copying that exact piece at the returned prefix boundary, and successfully syncing the
     * destination. The checkpoint/bytes row must be persisted together after sync; do not
     * append another piece before that update has succeeded. The caller holds exclusive access.
     */
    fun advanceAfterVerifiedSync(
        prefix: VerifiedPrefix,
        pieceIndex: Int,
        written: LongRange,
        syncedLength: Long,
    ): VerifiedPrefix? {
        if (prefix !is TrustedPrefix || prefix.owner !== this || pieceIndex != prefix.committedPieces) return null
        val expected = table.rangeFor(pieceIndex) ?: return null
        if (expected.first != prefix.committedBytes || written != expected || syncedLength != expected.last + 1) {
            return null
        }
        return TrustedPrefix(this, pieceIndex + 1, syncedLength)
    }

    /**
     * The caller supplies the size of the current owned destination and a stream at byte zero
     * from that same durable object, held exclusively for the entire verification/resume.
     * Never closes or skips the caller's stream. Only a rehashed nonempty prefix may justify
     * reviewing/trimming a suffix, and then only within the single uncommitted next piece.
     * Rejections never carry a truncate boundary.
     */
    fun recover(
        record: String?,
        actualLength: Long,
        durableInput: InputStream,
        checkActive: () -> Unit = {},
    ): Recovery {
        val candidate = when (val inspection = inspect(record)) {
            is Inspection.Rejected -> return Recovery.Rejected(inspection.reason)
            is Inspection.Candidate -> inspection
        }
        if (actualLength < candidate.committedBytes) return Recovery.Rejected(Rejection.SHORT_DESTINATION)
        val suffix = if (actualLength == candidate.committedBytes) null else {
            val next = table.rangeFor(candidate.committedPieces)
            if (candidate.committedPieces == 0 || next == null || actualLength > next.last + 1) {
                return Recovery.Rejected(Rejection.UNEXPLAINED_SUFFIX)
            }
            next.first until actualLength
        }
        return try {
            for (pieceIndex in 0 until candidate.committedPieces) {
                checkActive()
                val range = checkNotNull(table.rangeFor(pieceIndex))
                val bounded = PieceInput(durableInput, range.last - range.first + 1)
                if (!table.matchesPiece(pieceIndex, bounded, checkActive)) {
                    return Recovery.Rejected(if (bounded.remaining > 0) Rejection.SHORT_PREFIX
                        else Rejection.PIECE_MISMATCH)
                }
            }
            checkActive()
            Recovery.Verified(TrustedPrefix(this, candidate.committedPieces, candidate.committedBytes), suffix)
        } catch (_: IOException) {
            checkActive()
            Recovery.Rejected(Rejection.READ_FAILURE)
        }
    }

    private fun committedBytes(count: Int): Long? =
        if (count == 0) 0L else table.rangeFor(count - 1)?.let { it.last + 1 }

    /** Manufacture piece EOF without consuming a byte of the next piece or the suffix. */
    private class PieceInput(private val source: InputStream, length: Long) : InputStream() {
        var remaining: Long = length
            private set

        override fun read(): Int {
            if (remaining == 0L) return -1
            val value = source.read()
            if (value !in -1..255) throw IOException("Invalid byte count while rechecking a Metalink prefix.")
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return -1
            val requested = minOf(length.toLong(), remaining).toInt()
            val count = source.read(buffer, offset, requested)
            if (count !in -1..requested) throw IOException("Invalid read size while rechecking a Metalink prefix.")
            if (count > 0) remaining -= count
            return count
        }
    }

    companion object {
        private const val MAX_RECORD_LENGTH = 128
        private const val FINGERPRINT_LENGTH = 64
        private const val MAX_FILE_SIZE = MetalinkPieceTable.MAX_PIECE_BYTES * MetalinkPieceTable.MAX_PIECES

        fun bind(
            generation: Long,
            reference: MetalinkPieceReference,
            fullAlgorithm: String,
            expectedHash: String,
        ): MetalinkVerifiedPrefixCheckpoint? {
            val table = reference.table
            if (generation < 0 || !reference.matches(table.fileSize, fullAlgorithm, expectedHash)) return null
            val canonicalAlgorithm = canonicalDownloadHashAlgorithm(fullAlgorithm) ?: return null
            val normalizedHash = normalizeExpectedDownloadDigest(expectedHash, canonicalAlgorithm) ?: return null

            // Bind the whole-file reference AND the exact table; the same whole-file digest
            // is not permission to trust a different sequence or layout of piece digests.
            val fingerprint = MessageDigest.getInstance("SHA-256").run {
                update("ReiVex-Metalink-v1:${table.fileSize}:${table.pieceLength}:${table.algorithm}:".toByteArray(Charsets.US_ASCII))
                update("$canonicalAlgorithm:$normalizedHash:".toByteArray(Charsets.US_ASCII))
                digest(table.packedHex().toByteArray(Charsets.US_ASCII)).toLowerHex()
            }
            return MetalinkVerifiedPrefixCheckpoint(generation, table, fingerprint)
        }

        private fun String.canonicalDecimal(allowZero: Boolean): Long? {
            if (isEmpty() || length > 19 || any { it !in '0'..'9' } ||
                (length > 1 && startsWith('0'))) return null
            return toLongOrNull()?.takeIf { it > 0 || (allowZero && it == 0L) }
        }

        private fun ByteArray.toLowerHex(): String = buildString(size * 2) {
            val alphabet = "0123456789abcdef"
            for (byte in this@toLowerHex) {
                val unsigned = byte.toInt() and 0xff
                append(alphabet[unsigned ushr 4])
                append(alphabet[unsigned and 0x0f])
            }
        }
    }
}
