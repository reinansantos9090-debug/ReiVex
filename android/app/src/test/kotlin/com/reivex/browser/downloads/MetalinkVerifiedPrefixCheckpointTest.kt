package com.reivex.browser.downloads

import com.reivex.browser.downloads.MetalinkVerifiedPrefixCheckpoint.Inspection
import com.reivex.browser.downloads.MetalinkVerifiedPrefixCheckpoint.Recovery
import com.reivex.browser.downloads.MetalinkVerifiedPrefixCheckpoint.Rejection
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MetalinkVerifiedPrefixCheckpointTest {
    private val sha256 = "SHA-256"
    private val sha512 = "SHA-512"
    private val fullDigest = digest("abcde".toByteArray(), sha256)
    private val reference = reference(listOf("abc", "de"))

    @Test fun anOrderedSyncedAppendReDerivesTheShortFinalPieceBoundary() {
        val binding = binding()
        val empty = requireNotNull(binding.emptyPrefix(0))
        assertNull(binding.emptyPrefix(1))
        assertEquals(Inspection.Candidate(0, 0), binding.inspect(binding.encode(empty)))
        assertNull(binding.advanceAfterVerifiedSync(empty, 1, 3L..4L, 5))
        assertNull(binding.advanceAfterVerifiedSync(empty, 0, 0L..2L, 2))
        assertNull(binding.advanceAfterVerifiedSync(empty, 0, 1L..2L, 3))
        val first = requireNotNull(binding.advanceAfterVerifiedSync(empty, 0, 0L..2L, 3))
        assertNull(binding.advanceAfterVerifiedSync(first, 0, 0L..2L, 3))
        assertNull(binding.advanceAfterVerifiedSync(first, 1, 3L..5L, 6))
        assertNull(binding.advanceAfterVerifiedSync(first, 1, 3L..4L, 6))
        val complete = requireNotNull(binding.advanceAfterVerifiedSync(first, 1, 3L..4L, 5))
        assertEquals(Inspection.Candidate(2, 5), binding.inspect(binding.encode(complete)))
        assertNull(binding.advanceAfterVerifiedSync(complete, 2, 5L..5L, 6))
        assertNull(binding().encode(complete))
        assertNull(binding().advanceAfterVerifiedSync(first, 1, 3L..4L, 5))
    }

    @Test fun aStoredPrefixOnlyBecomesTrustedAfterARealRehash() {
        val old = binding()
        val record = old.firstRecord()
        val reopened = binding()
        assertEquals(Inspection.Candidate(1, 3), reopened.inspect(record))
        val result = reopened.recover(record, 3, "abc".byteInputStream()) as Recovery.Verified
        assertEquals(3L, result.prefix.committedBytes)
        assertEquals(1, result.prefix.committedPieces)
        assertNull(result.uncommittedSuffix)
        assertNotNull(reopened.advanceAfterVerifiedSync(result.prefix, 1, 3L..4L, 5))
        assertEquals(Recovery.Rejected(Rejection.PIECE_MISMATCH), reopened.recover(record, 3, "abx".byteInputStream()))
    }

    @Test fun appendAndRecoveryAllowZeroLengthOnlyForAnEmptyOwnedDestination() {
        val binding = binding()
        val record = binding.encode(requireNotNull(binding.emptyPrefix(0)))
        val recovered = binding.recover(record, 0, noRead()) as Recovery.Verified
        assertEquals(0L, recovered.prefix.committedBytes)
        assertNull(recovered.uncommittedSuffix)
        assertEquals(Recovery.Rejected(Rejection.UNEXPLAINED_SUFFIX), binding.recover(record, 1, noRead()))
        assertEquals(Recovery.Rejected(Rejection.SHORT_DESTINATION), binding.recover(record, -1, noRead()))
    }

    @Test fun noStaleOrMalformedRowCanReadTheDestinationOrRecommendTruncation() {
        val binding = binding()
        val valid = binding.firstRecord()
        val stale = binding(generation = 8)
        assertEquals(Inspection.Rejected(Rejection.MISSING), binding.inspect(null))
        assertEquals(Recovery.Rejected(Rejection.MISSING), binding.recover(null, 5, noRead()))
        assertEquals(Inspection.Rejected(Rejection.STALE_GENERATION), stale.inspect(valid))
        assertEquals(Recovery.Rejected(Rejection.STALE_GENERATION), stale.recover(valid, 5, noRead()))

        val fields = valid.split(':')
        for ((index, bad) in listOf(
            0 to "v2", 1 to "-1", 1 to "07", 1 to "9223372036854775808", 2 to "g".repeat(64),
            2 to "A".repeat(64), 3 to "0", 3 to Long.MAX_VALUE.toString(), 4 to "03",
            4 to "2049", 4 to "3", 4 to "9223372036854775808", 4 to "1\n",
        )) {
            val broken = fields.toMutableList().also { it[index] = bad }.joinToString(":")
            assertEquals(broken, Inspection.Rejected(Rejection.MALFORMED), binding.inspect(broken))
            assertEquals(broken, Recovery.Rejected(Rejection.MALFORMED), binding.recover(broken, 5, noRead()))
        }
        assertEquals(Inspection.Rejected(Rejection.MALFORMED), binding.inspect(valid + ":anything"))
        assertEquals(Inspection.Rejected(Rejection.MALFORMED), binding.inspect("v".repeat(16_384)))
    }

    @Test fun aDifferentWholeReferenceOrAnyChangeToLayoutOrPieceHashesInvalidatesTheRecord() {
        val record = binding().firstRecord()
        val alternateFull = digest("newer".toByteArray(), sha256)
        val alternatives = listOf(
            binding(reference = reference(listOf("abc", "dx"))),
            binding(reference = reference(listOf("ab", "cd", "e"))),
            binding(reference = reference(listOf("abc", "de"), pieceAlgorithm = sha512)),
            binding(reference = reference(listOf("abc", "d"), full = fullDigest)),
            binding(reference = reference(listOf("abc", "de"), full = alternateFull), full = alternateFull),
        )
        for (changed in alternatives) {
            assertEquals(Inspection.Rejected(Rejection.REFERENCE_MISMATCH), changed.inspect(record))
            assertEquals(Recovery.Rejected(Rejection.REFERENCE_MISMATCH), changed.recover(record, 5, noRead()))
        }
        assertNull(MetalinkVerifiedPrefixCheckpoint.bind(7, reference, sha256, alternateFull))
        assertNull(MetalinkVerifiedPrefixCheckpoint.bind(-1, reference, sha256, fullDigest))
        assertEquals(Inspection.Candidate(1, 3),
            binding(full = fullDigest.uppercase(), fullAlgorithm = "sha256").inspect(record))
        val fullSha512 = digest("abcde".toByteArray(), sha512)
        val sha512Binding = binding(reference = reference(listOf("abc", "de"), full = fullSha512,
            fullAlgorithm = sha512), full = fullSha512, fullAlgorithm = sha512)
        assertEquals(Inspection.Rejected(Rejection.REFERENCE_MISMATCH), sha512Binding.inspect(record))
        assertEquals(Inspection.Candidate(1, 3), sha512Binding.inspect(sha512Binding.firstRecord()))
    }

    @Test fun aCrashSuffixIsNeverReadAndOnlyReportedAfterThePrefixPasses() {
        val binding = binding()
        val record = binding.firstRecord()
        val input = ObservedInput("abcde".toByteArray())
        val recovered = binding.recover(record, 5, input) as Recovery.Verified
        assertEquals(3L..4L, recovered.uncommittedSuffix)
        assertEquals(3, input.bytesRead)
        assertFalse(input.closed)
        assertEquals('d'.code, input.read())
        val differentSuffix = binding.recover(record, 4, "abcX".byteInputStream()) as Recovery.Verified
        assertEquals(3L..3L, differentSuffix.uncommittedSuffix)

        assertEquals(Recovery.Rejected(Rejection.PIECE_MISMATCH), binding.recover(record, 5, "abXde".byteInputStream()))
        assertEquals(Recovery.Rejected(Rejection.UNEXPLAINED_SUFFIX), binding.recover(record, 6, noRead()))
        assertEquals(Recovery.Rejected(Rejection.SHORT_DESTINATION), binding.recover(record, 2, noRead()))
        assertEquals(Recovery.Rejected(Rejection.SHORT_PREFIX), binding.recover(record, 5, "ab".byteInputStream()))
    }

    @Test fun everyCommittedPieceIsCheckedAndMoreThanOneUncommittedPieceIsNotRecoverable() {
        val binding = binding(reference = reference(listOf("ab", "cd", "e")))
        val first = requireNotNull(binding.advanceAfterVerifiedSync(requireNotNull(binding.emptyPrefix(0)), 0, 0L..1L, 2))
        val firstRecord = binding.encode(first)
        assertEquals(Recovery.Rejected(Rejection.UNEXPLAINED_SUFFIX), binding.recover(firstRecord, 5, noRead()))
        val second = requireNotNull(binding.advanceAfterVerifiedSync(first, 1, 2L..3L, 4))
        val secondRecord = binding.encode(second)
        for (wrong in listOf("axcde", "abcxe")) {
            assertEquals(Recovery.Rejected(Rejection.PIECE_MISMATCH), binding.recover(secondRecord, 5, wrong.byteInputStream()))
        }
        val last = requireNotNull(binding.advanceAfterVerifiedSync(second, 2, 4L..4L, 5))
        val input = ObservedInput("abcde".toByteArray())
        val full = binding.recover(binding.encode(last), 5, input) as Recovery.Verified
        assertEquals(5L, full.prefix.committedBytes)
        assertEquals(3, full.prefix.committedPieces)
        assertNull(full.uncommittedSuffix)
        assertEquals(5, input.bytesRead)
        assertEquals(Recovery.Rejected(Rejection.UNEXPLAINED_SUFFIX), binding.recover(binding.encode(last), 6, noRead()))
    }

    @Test fun cancellationIsPropagatedAndReadsAreBoundedByChunkAndCommittedBytes() {
        val data = ByteArray(192 * 1024 + 1) { (it * 7).toByte() }
        val width = 192 * 1024
        val table = requireNotNull(MetalinkPieceTable.create(data.size.toLong(), width.toLong(), sha512,
            listOf(digest(data.copyOfRange(0, width), sha512), digest(data.copyOfRange(width, data.size), sha512))))
        val full = digest(data, sha256)
        val binding = binding(reference = requireNotNull(MetalinkPieceReference.bind(table, data.size.toLong(), sha256, full)), full = full)
        val prefix = requireNotNull(binding.advanceAfterVerifiedSync(requireNotNull(binding.emptyPrefix(0)),
            0, 0L until width.toLong(), width.toLong()))
        val record = binding.encode(prefix)
        val source = ObservedInput(data)
        assertThrows(CancellationException::class.java) {
            binding.recover(record, data.size.toLong(), source) {
                if (source.bytesRead > 0) throw CancellationException("paused")
            }
        }
        assertEquals(64 * 1024, source.bytesRead)
        assertFalse(source.closed)
        val fresh = ObservedInput(data)
        val verified = binding.recover(record, data.size.toLong(), fresh) as Recovery.Verified
        assertEquals(width, fresh.bytesRead)
        assertEquals(64 * 1024, fresh.maxSingleRequest)
        assertEquals(width.toLong()..width.toLong(), verified.uncommittedSuffix)
        assertFalse(fresh.closed)
    }

    @Test fun anIoFailureAndAnInvalidStreamCountAreNotEvidenceOfACommittedPrefix() {
        val binding = binding()
        val record = binding.firstRecord()
        val throwing = object : InputStream() { override fun read(): Int = throw IOException("fixture error") }
        val overreporting = object : InputStream() {
            override fun read(): Int = error("bulk read expected")
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = length + 1
        }
        for (input in listOf(throwing, overreporting)) {
            assertEquals(Recovery.Rejected(Rejection.READ_FAILURE), binding.recover(record, 3, input))
        }
    }

    private fun MetalinkVerifiedPrefixCheckpoint.firstRecord(): String {
        val empty = requireNotNull(emptyPrefix(0L))
        return requireNotNull(encode(requireNotNull(advanceAfterVerifiedSync(empty, 0, 0L..2L, 3))))
    }

    private fun binding(
        generation: Long = 7, reference: MetalinkPieceReference = this.reference, full: String = fullDigest,
        fullAlgorithm: String = sha256,
    ) = requireNotNull(MetalinkVerifiedPrefixCheckpoint.bind(generation, reference, fullAlgorithm, full))

    private fun reference(
        pieces: List<String>, pieceAlgorithm: String = sha256, full: String = fullDigest, fullAlgorithm: String = sha256,
    ): MetalinkPieceReference {
        val encoded = pieces.map { it.toByteArray() }
        val size = encoded.sumOf { it.size }.toLong()
        val table = requireNotNull(MetalinkPieceTable.create(size, encoded.first().size.toLong(), pieceAlgorithm,
            encoded.map { digest(it, pieceAlgorithm) }))
        return requireNotNull(MetalinkPieceReference.bind(table, size, fullAlgorithm, full))
    }

    private fun digest(bytes: ByteArray, algorithm: String): String =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    private fun noRead(): InputStream = object : InputStream() {
        override fun read(): Int = error("Rejected recovery consumed bytes")
    }

    private class ObservedInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var bytesRead = 0
            private set
        var maxSingleRequest = 0
            private set
        var closed = false
            private set

        override fun read(): Int {
            maxSingleRequest = maxOf(maxSingleRequest, 1)
            return super.read().also { if (it >= 0) bytesRead++ }
        }

        override fun read(data: ByteArray, offset: Int, count: Int): Int {
            maxSingleRequest = maxOf(maxSingleRequest, count)
            return super.read(data, offset, count).also { if (it > 0) bytesRead += it }
        }

        override fun close() {
            closed = true
            super.close()
        }
    }
}
