package com.reivex.browser.downloads

import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** Compares local bytes against an explicitly reviewed reference; this does not authenticate either. */
internal object MetalinkLocalVerification {
    enum class Status { MATCH, HASH_MISMATCH, PIECE_MISMATCH, SHORT, EXTRA, INVALID_REFERENCE }

    data class Result(
        val status: Status,
        /** Bytes checked within the declared size; does not include the extra-byte probe. */
        val verifiedLength: Long = 0L,
        val wholeHashMatches: Boolean? = null,
        val checkedPieces: Int = 0,
        val mismatchedPieces: Int = 0,
        /** One-based index; incomplete pieces are not counted as mismatches. */
        val firstMismatchedPiece: Int? = null,
    )

    /** Reads once from the stream's current position. The caller owns the stream and handles I/O or cancellation. */
    fun verify(
        file: MetalinkImportParser.File,
        input: InputStream,
        checkActive: () -> Unit = {},
    ): Result {
        val reference = file.digest?.takeIf { strongMetalinkHash(it.algorithm) }
            ?: return Result(Status.INVALID_REFERENCE)
        val expected = normalizeExpectedDownloadDigest(reference.hex, reference.algorithm)
            ?: return Result(Status.INVALID_REFERENCE)
        val table = file.pieceTable
        if (file.size < 0L || (table != null && table.fileSize != file.size)) {
            return Result(Status.INVALID_REFERENCE)
        }
        val whole = MessageDigest.getInstance(requireNotNull(canonicalDownloadHashAlgorithm(reference.algorithm)))
        val hashingInput = DigestInputStream(input, whole)
        val bounded = PieceInput(hashingInput)
        var checked = 0
        var mismatches = 0
        var firstMismatch: Int? = null
        var consumed = 0L
        fun result(status: Status, wholeMatches: Boolean? = null) =
            Result(status, consumed, wholeMatches, checked, mismatches, firstMismatch)

        if (table == null) {
            bounded.resetLimit(file.size)
            drain(bounded, checkActive)
            consumed = file.size - bounded.remaining
            if (bounded.remaining != 0L) return result(Status.SHORT)
        } else {
            repeat(table.pieceCount) { index ->
                val range = requireNotNull(table.rangeFor(index))
                val length = range.last - range.first + 1
                bounded.resetLimit(length)
                val matched = table.matchesPiece(index, bounded, checkActive)
                consumed += length - bounded.remaining
                if (bounded.remaining != 0L) return result(Status.SHORT)
                checked++
                if (!matched) {
                    mismatches++
                    if (firstMismatch == null) firstMismatch = index + 1
                }
            }
        }
        checkActive()
        // Probe the original stream, not the digesting stream: extra bytes are not part of a valid reference.
        if (input.read() != -1) return result(Status.EXTRA)
        checkActive()
        val expectedBytes = ByteArray(expected.length / 2) { index ->
            ((expected[index * 2].digitToInt(16) shl 4) or expected[index * 2 + 1].digitToInt(16)).toByte()
        }
        val wholeMatches = MessageDigest.isEqual(expectedBytes, whole.digest())
        return result(when {
            !wholeMatches -> Status.HASH_MISMATCH
            mismatches > 0 -> Status.PIECE_MISMATCH
            else -> Status.MATCH
        }, wholeMatches)
    }

    private fun drain(input: PieceInput, checkActive: () -> Unit) {
        if (input.remaining == 0L) return
        val buffer = ByteArray(minOf(64L * 1024, input.remaining).toInt())
        while (input.remaining > 0L) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) return
            // A nonstandard provider may return zero for a non-empty request.
            if (count == 0) {
                checkActive()
                if (input.read() == -1) return
            }
        }
    }

    private class PieceInput(private val source: InputStream) : InputStream() {
        var remaining: Long = 0L
            private set

        fun resetLimit(length: Long) {
            remaining = length
        }

        override fun read(): Int {
            if (remaining == 0L) return -1
            return source.read().also { if (it != -1) remaining-- }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return -1
            return source.read(buffer, offset, minOf(remaining, length.toLong()).toInt())
                .also { if (it > 0) remaining -= it }
        }
    }
}
