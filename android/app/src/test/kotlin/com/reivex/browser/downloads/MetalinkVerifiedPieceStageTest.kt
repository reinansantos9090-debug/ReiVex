package com.reivex.browser.downloads

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetalinkVerifiedPieceStageTest {
    @get:Rule val storage = TemporaryFolder()

    private val directory: File get() = storage.root.canonicalFile

    @Test fun returnsOnlyVerifiedBytesAtTheExactShortFinalPieceRange() {
        val reference = table("SHA-512", "abc".toByteArray(), "de".toByteArray())
        val source = TrackedSource("de".toByteArray())
        val result = stage(reference, 1, source, 2) as MetalinkVerifiedPieceStage.Result.Ready
        result.stage.use {
            assertEquals(1, it.pieceIndex)
            assertEquals(3L..4L, it.range)
            assertEquals(2L, it.sizeBytes)
            assertEquals(2L, directory.listFiles()!!.single().length())
            assertArrayEquals("de".toByteArray(), it.input.readBytes())
            assertEquals(-1, it.input.read())
            assertFalse(source.closed)
            // The verified descriptor can also be closed directly.
            it.input.close()
        }
        assertFalse(source.closed)
        assertEmpty()
    }

    @Test fun shortWrongAndOverlongBodiesNeverReturnAStage() {
        val reference = table("SHA-256", "abc".toByteArray())
        val cases = listOf(
            "ab" to MetalinkVerifiedPieceStage.Rejection.SHORT_BODY,
            "xbc" to MetalinkVerifiedPieceStage.Rejection.HASH_MISMATCH,
            "abc ignored" to MetalinkVerifiedPieceStage.Rejection.EXTRA_BYTE,
        )
        for ((body, rejection) in cases) {
            val source = TrackedSource(body.toByteArray())
            assertEquals(MetalinkVerifiedPieceStage.Result.Rejected(rejection), stage(reference, 0, source, 3))
            assertFalse(source.closed)
            assertEmpty()
            if (rejection == MetalinkVerifiedPieceStage.Rejection.EXTRA_BYTE) assertEquals(4, source.consumed)
        }
    }

    @Test fun oversizedOrInvalidPieceDoesNotReadOrCreateAFile() {
        val reference = table("SHA-256", "abc".toByteArray())
        val source = TrackedSource("abc".toByteArray())
        assertEquals(MetalinkVerifiedPieceStage.Result.Rejected(MetalinkVerifiedPieceStage.Rejection.INSUFFICIENT_BUDGET),
            stage(reference, 0, source, 2))
        assertEquals(MetalinkVerifiedPieceStage.Result.Rejected(MetalinkVerifiedPieceStage.Rejection.INVALID_PIECE),
            stage(reference, 1, source, Long.MAX_VALUE))
        assertEquals(0, source.consumed)
        assertEmpty()
    }

    @Test fun cancellationAfterOneBoundedWriteRemovesThePrivateStage() {
        val piece = ByteArray(130_000) { it.toByte() }
        val reference = table("SHA-256", piece)
        val source = TrackedSource(piece)
        assertThrows(CancellationException::class.java) {
            stage(reference, 0, source, piece.size.toLong()) {
                if (source.consumed > 0) {
                    assertEquals(source.consumed.toLong(), directory.listFiles()!!.single().length())
                    throw CancellationException("cancelled after first read")
                }
            }
        }
        assertEquals(64 * 1024, source.consumed)
        assertFalse(source.closed)
        assertEmpty()
    }

    @Test fun readFailurePropagatesWithoutLeavingPartialBytesOrClosingTheSource() {
        val piece = ByteArray(100_000) { it.toByte() }
        val reference = table("SHA-256", piece)
        val source = TrackedSource(piece)
        val throwing = object : FilterInputStream(source) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (source.consumed > 0) throw IOException("source disconnected")
                return super.read(buffer, offset, length)
            }
        }
        assertEquals("source disconnected", assertThrows(IOException::class.java) {
            stage(reference, 0, throwing, piece.size.toLong())
        }.message)
        assertEquals(64 * 1024, source.consumed)
        assertFalse(source.closed)
        assertEmpty()
    }

    @Test fun nonstandardZeroByteReadsMakeProgressWithoutWritingTheProbe() {
        val contents = "abc".toByteArray()
        val source = TrackedSource(contents)
        val alwaysZeroBulk = object : FilterInputStream(source) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0
        }
        val result = stage(table("SHA-256", contents), 0, alwaysZeroBulk, 3) as MetalinkVerifiedPieceStage.Result.Ready
        result.stage.use {
            assertEquals(3, source.consumed)
            assertArrayEquals(contents, it.input.readBytes())
            assertEquals(3L, directory.listFiles()!!.single().length())
        }
        assertEmpty()
    }

    @Test fun symlinkAndTraversalDirectoryAliasesCannotWriteAnywhere() {
        val child = storage.newFolder("private")
        val sentinel = File(child, "keep").apply { writeText("intact") }
        val alias = File(directory, "link")
        Files.createSymbolicLink(alias.toPath(), child.toPath())
        try {
            val reference = table("SHA-256", "abc".toByteArray())
            val source = TrackedSource("abc".toByteArray())
            val expected = MetalinkVerifiedPieceStage.Result.Rejected(MetalinkVerifiedPieceStage.Rejection.INVALID_DIRECTORY)
            assertEquals(expected, MetalinkVerifiedPieceStage.stage(reference, 0, source, alias, 3))
            assertEquals(expected, MetalinkVerifiedPieceStage.stage(reference, 0, source, File(child, "../private"), 3))
            assertEquals(0, source.consumed)
            assertEquals(listOf("keep"), child.list()!!.toList())
            assertEquals("intact", sentinel.readText())
        } finally {
            assertTrue(alias.delete())
        }
    }

    private fun stage(
        table: MetalinkPieceTable,
        index: Int,
        input: InputStream,
        budget: Long,
        checkActive: () -> Unit = {},
    ) = MetalinkVerifiedPieceStage.stage(table, index, input, directory, budget, checkActive)

    private fun assertEmpty() = assertTrue(directory.listFiles()!!.isEmpty())

    private fun table(algorithm: String, vararg pieces: ByteArray): MetalinkPieceTable {
        val expected = pieces.map { piece ->
            MessageDigest.getInstance(algorithm).digest(piece).joinToString("") { "%02x".format(it) }
        }
        return requireNotNull(MetalinkPieceTable.create(pieces.sumOf { it.size.toLong() },
            pieces.first().size.toLong(), algorithm, expected))
    }

    private class TrackedSource(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        val consumed: Int get() = pos
        var closed = false
            private set

        override fun close() {
            closed = true
        }
    }
}
