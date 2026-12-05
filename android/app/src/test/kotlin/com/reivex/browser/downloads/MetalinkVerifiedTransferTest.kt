package com.reivex.browser.downloads

import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetalinkVerifiedTransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val preferred0 = byteArrayOf(1, 2, 3)
    private val preferred1 = byteArrayOf(4, 5)
    private val expected = preferred0 + preferred1
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private val table = requireNotNull(MetalinkPieceTable.create(5, 3, "SHA-256", listOf(sha(preferred0), sha(preferred1))))
    private val reference = requireNotNull(MetalinkPieceReference.bind(table, 5, "SHA-256", sha(expected)))
    private val binding = requireNotNull(MetalinkVerifiedPrefixCheckpoint.bind(1, reference, "SHA-256", sha(expected)))

    private class Output(var bytes: ByteArray = byteArrayOf()) : MetalinkVerifiedTransfer.OwnedOutput {
        val operations = mutableListOf<String>()
        override fun length(): Long = bytes.size.toLong()
        override fun openFromStart(): InputStream = bytes.inputStream()
        override fun truncateAndSync(length: Long) {
            operations += "truncate:$length"
            bytes = bytes.copyOf(length.toInt())
        }
        override fun appendAndSync(stage: MetalinkVerifiedPieceStage): Long {
            require(stage.range.first == bytes.size.toLong())
            val data = stage.input.readBytes()
            require(data.size.toLong() == stage.sizeBytes)
            bytes += data
            operations += "sync:${bytes.size}"
            return length()
        }
    }

    private fun fetched(index: Int, bytes: ByteArray): MetalinkVerifiedPieceFetcher.Result = when (val outcome =
        MetalinkVerifiedPieceStage.stage(table, index, bytes.inputStream(), temp.root.canonicalFile, 64)) {
        is MetalinkVerifiedPieceStage.Result.Ready -> MetalinkVerifiedPieceFetcher.Result.Ready(outcome.stage)
        is MetalinkVerifiedPieceStage.Result.Rejected -> MetalinkVerifiedPieceFetcher.Result.Failed(
            MetalinkVerifiedPieceFetcher.Reason.PIECE_REJECTED, pieceRejection = outcome.reason,
        )
    }

    @Test fun retainsVerifiedPrefixAndUsesApprovedAlternateForTheNextPiece() = runBlocking<Unit> {
        val output = Output()
        val fetchedIndices = mutableListOf<Pair<Int, Int>>()
        var persisted: String? = null
        val result = MetalinkVerifiedTransfer.run(binding, table, null, 0, 2, output, {}, { source, index ->
            fetchedIndices += source to index
            fetched(index, if (index == 0) preferred0 else if (source == 0) byteArrayOf(9, 9) else preferred1)
        }) { previous, next, _, bytes ->
            assertEquals(persisted, previous)
            assertEquals("sync:$bytes", output.operations.last())
            persisted = next
            output.operations += "save:$bytes"
            true
        }
        assertEquals(MetalinkVerifiedTransfer.Result.COMPLETE, result)
        assertEquals(listOf(0 to 0, 0 to 1, 1 to 1), fetchedIndices)
        assertEquals(listOf("sync:3", "save:3", "sync:5", "save:5"), output.operations)
        assertArrayEquals(expected, output.bytes)
        assertNotNull(persisted)
    }

    @Test fun serverCooldownStopsTheAttemptBeforeTryingAnotherSource() {
        val output = Output()
        val failure = assertThrows(DownloadRetryableHttpFailure::class.java) {
            runBlocking<Unit> {
                MetalinkVerifiedTransfer.run(binding, table, null, 0, 2, output, {}, { source, index ->
                    assertEquals(0, source)
                    assertEquals(0, index)
                    MetalinkVerifiedPieceFetcher.Result.Failed(
                        MetalinkVerifiedPieceFetcher.Reason.RESPONSE_REJECTED, 503, retryAfterDelayMillis = 12_001,
                    )
                }) { _, _, _, _ -> error("Cannot persist a rejected body") }
            }
        }
        assertEquals(503, failure.status)
        assertEquals("13", failure.retryAfter)
        assertEquals(0L, output.length())
    }

    @Test fun retriesOnlyTheUncommittedSuffixAfterCancellation() = runBlocking<Unit> {
        val output = Output()
        var committed: String? = null
        try {
            MetalinkVerifiedTransfer.run(binding, table, null, 0, 2, output, {
                if (output.length() == 5L) throw CancellationException("test cancellation")
            }, { _, index -> fetched(index, if (index == 0) preferred0 else preferred1) }) { _, record, _, new ->
                assertEquals(3L, new)
                committed = record
                true
            }
            error("Expected cancellation")
        } catch (_: CancellationException) {
            assertNotNull(committed)
        }
        val result = MetalinkVerifiedTransfer.run(binding, table, committed, 3, 2, output, {}, { _, index ->
            assertEquals(1, index)
            fetched(index, preferred1)
        }) { _, _, old, new -> old == 3L && new == 5L }
        assertEquals(MetalinkVerifiedTransfer.Result.COMPLETE, result)
        assertEquals(listOf("sync:3", "sync:5", "truncate:3", "sync:5"), output.operations)
        assertArrayEquals(expected, output.bytes)
    }

    @Test fun corruptOrUnownedBytesNeverReachTheWriter() = runBlocking<Unit> {
        val trusted = requireNotNull(binding.emptyPrefix(0))
        val first = requireNotNull(binding.advanceAfterVerifiedSync(trusted, 0, 0L..2L, 3))
        val saved = requireNotNull(binding.encode(first))
        val output = Output(byteArrayOf(9, 9, 9))
        val guard: suspend (Int, Int) -> MetalinkVerifiedPieceFetcher.Result = { _, _ -> error("Unexpected fetch") }
        val store: (String?, String, Long, Long) -> Boolean = { _, _, _, _ -> error("Unexpected persistence") }
        assertEquals(MetalinkVerifiedTransfer.Result.UNTRUSTED_PARTIAL,
            MetalinkVerifiedTransfer.run(binding, table, saved, 3, 2, output, {}, guard, store))
        assertEquals(MetalinkVerifiedTransfer.Result.UNTRUSTED_PARTIAL,
            MetalinkVerifiedTransfer.run(binding, table, null, 0, 2, output, {}, guard, store))
        assertEquals(emptyList<String>(), output.operations)
    }
}
