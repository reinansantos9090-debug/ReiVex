package com.reivex.browser.downloads

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.reivex.browser.downloads.MetalinkLocalVerification.Status

class MetalinkLocalVerificationTest {
    @Test fun checksWholeAndPieceHashesInSinglePassWithShortLastPiece() {
        val file = reference("ABCDE", listOf("AB", "CD", "E"), whole = "SHA-512")
        val input = ObservedSource("ABCDE".toByteArray())
        val result = MetalinkLocalVerification.verify(file, input)
        assertEquals(Status.MATCH, result.status)
        assertEquals(true, result.wholeHashMatches)
        assertEquals(3, result.checkedPieces)
        assertEquals(0, result.mismatchedPieces)
        assertNull(result.firstMismatchedPiece)
        assertEquals(5L, result.verifiedLength)
        assertEquals(5, input.bytesTaken)
        assertEquals(1, input.eofProbes)
        assertFalse(input.closed)
    }

    @Test fun wholeHashMustMatchEvenWhenAllPiecesMatch() {
        val result = MetalinkLocalVerification.verify(
            reference("ABXDE", listOf("AB", "CD", "E")), "ABCDE".byteInputStream(),
        )
        assertEquals(Status.HASH_MISMATCH, result.status)
        assertEquals(false, result.wholeHashMatches)
        assertEquals(3, result.checkedPieces)
        assertEquals(0, result.mismatchedPieces)
    }

    @Test fun reportsOneBasedFirstMismatchAndCountWhenWholeHashMatches() {
        val result = MetalinkLocalVerification.verify(
            reference("ABCDE", listOf("AB", "XX", "Y")), "ABCDE".byteInputStream(),
        )
        assertEquals(Status.PIECE_MISMATCH, result.status)
        assertEquals(true, result.wholeHashMatches)
        assertEquals(3, result.checkedPieces)
        assertEquals(2, result.mismatchedPieces)
        assertEquals(2, result.firstMismatchedPiece)
    }

    @Test fun distinguishesShortAndExtraWithoutTurningPartialPieceIntoMismatch() {
        val file = reference("ABCDE", listOf("AB", "CD", "E"))
        val short = MetalinkLocalVerification.verify(file, "XXC".byteInputStream())
        assertEquals(Status.SHORT, short.status)
        assertEquals(3L, short.verifiedLength)
        assertEquals(1, short.checkedPieces)
        assertEquals(1, short.mismatchedPieces)
        assertEquals(1, short.firstMismatchedPiece)
        assertNull(short.wholeHashMatches)

        val input = ObservedSource("ABCDEXYZ".toByteArray())
        val extra = MetalinkLocalVerification.verify(file, input)
        assertEquals(Status.EXTRA, extra.status)
        assertEquals(5L, extra.verifiedLength)
        assertEquals(3, extra.checkedPieces)
        assertEquals(6, input.bytesTaken)
        assertNull(extra.wholeHashMatches)
    }

    @Test fun permitsEmptyAndNonemptyReferencesWithoutOptionalPieces() {
        val empty = MetalinkLocalVerification.verify(reference(""), "".byteInputStream())
        assertEquals(Status.MATCH, empty.status)
        assertEquals(0L, empty.verifiedLength)
        val direct = MetalinkLocalVerification.verify(
            reference("abc", whole = "SHA-512"), ObservedSource("abc".toByteArray(), initialZero = true),
        )
        assertEquals(Status.MATCH, direct.status)
        assertEquals(0, direct.checkedPieces)
        assertEquals(Status.EXTRA, MetalinkLocalVerification.verify(reference(""), "a".byteInputStream()).status)
        assertEquals(Status.SHORT, MetalinkLocalVerification.verify(reference("abc"), "ab".byteInputStream()).status)
    }

    @Test fun rejectsMissingWeakMalformedOrInconsistentReferenceWithoutAnyRead() {
        val valid = reference("ABC", listOf("AB", "C"))
        val input = ObservedSource("ABC".toByteArray())
        listOf(
            valid.copy(digest = null),
            valid.copy(digest = MetalinkImportParser.Digest("SHA-1", "1".repeat(40))),
            valid.copy(digest = MetalinkImportParser.Digest("SHA-256", "not a digest")),
            valid.copy(size = -1),
            valid.copy(size = 4),
        ).forEach { candidate ->
            assertEquals(Status.INVALID_REFERENCE, MetalinkLocalVerification.verify(candidate, input).status)
        }
        assertEquals(0, input.bytesTaken)
        assertEquals(0, input.eofProbes)
        assertFalse(input.closed)
    }

    @Test fun readFailureAndCancellationAreNotReportedAsVerifiedOrClosed() {
        val failure = object : InputStream() {
            override fun read(): Int = throw IOException("local I/O failure")
        }
        assertThrows(IOException::class.java) {
            MetalinkLocalVerification.verify(reference("ABC"), failure)
        }
        val data = "x".repeat(64 * 1024 + 3)
        val input = ObservedSource(data.toByteArray())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            MetalinkLocalVerification.verify(reference(data), input) {
                if (++checks == 2) throw CancellationException()
            }
        }
        assertEquals(64 * 1024, input.bytesTaken)
        assertTrue(input.largestRequest <= 64 * 1024)
        assertFalse(input.closed)
    }

    private fun reference(data: String, pieces: List<String>? = null, whole: String = "SHA-256") =
        MetalinkImportParser.File(
            name = "local.txt",
            size = data.toByteArray().size.toLong(),
            digest = MetalinkImportParser.Digest(whole, hash(data, whole)),
            sources = emptyList(),
            pieceTable = pieces?.let { parts ->
                requireNotNull(MetalinkPieceTable.create(data.toByteArray().size.toLong(), 2L, "SHA-256",
                    parts.map { hash(it, "SHA-256") }))
            },
        )

    private fun hash(value: String, algorithm: String): String =
        MessageDigest.getInstance(algorithm).digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private class ObservedSource(data: ByteArray, private var initialZero: Boolean = false) : InputStream() {
        private val input = ByteArrayInputStream(data)
        var bytesTaken = 0
        var eofProbes = 0
        var closed = false
        var largestRequest = 0

        override fun read(): Int = input.read().also { if (it == -1) eofProbes++ else bytesTaken++ }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            largestRequest = maxOf(largestRequest, length)
            if (initialZero) {
                initialZero = false
                return 0
            }
            return input.read(bytes, offset, length).also { if (it == -1) eofProbes++ else bytesTaken += it }
        }

        override fun close() {
            closed = true
        }
    }
}
