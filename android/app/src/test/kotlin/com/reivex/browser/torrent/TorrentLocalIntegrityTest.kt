package com.reivex.browser.torrent

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TorrentLocalIntegrityTest {
    @get:Rule val temp = TemporaryFolder()
    private val root: Path get() = temp.root.toPath()
    private fun put(name: String, text: String) = Files.write(root.resolve(name), text.toByteArray())
    private fun hashes(bytes: ByteArray, pieceSize: Int) = bytes.toList().chunked(pieceSize).map { part ->
        MessageDigest.getInstance("SHA-1").digest(part.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private fun hashes(text: String, pieceSize: Int) = hashes(text.toByteArray(), pieceSize)

    @Test fun readsAcrossFileBoundaryAndShortTailWithoutFileChanges() = runBlocking {
        val a = put("a", "abc")
        val b = put("b", "defghij")
        val parts = listOf(TorrentLocalPart("a", 0, 3), TorrentLocalPart("b", 3, 7))
        val progress = mutableListOf<Pair<Int, Int>>()
        val refs = hashes("abcdefghij", 4)
        assertEquals(TorrentLocalReport(3, 0, 0), TorrentLocalIntegrity.verify(root, parts, 10, 4, 3,
            refs::get) { done, total -> progress += done to total })
        assertEquals(0 to 3, progress.first())
        assertEquals(3 to 3, progress.last())
        assertArrayEquals("abc".toByteArray(), Files.readAllBytes(a))
        assertArrayEquals("defghij".toByteArray(), Files.readAllBytes(b))
        assertEquals(setOf("a", "b"), temp.root.list()!!.toSet())
    }

    @Test fun incompleteOrMissingIsNotReportedAsMismatch() = runBlocking {
        put("a", "abq")
        put("c", "h")
        val refs = hashes("abcdefghi", 3)
        val parts = listOf(TorrentLocalPart("a", 0, 3), TorrentLocalPart("b", 3, 3), TorrentLocalPart("c", 6, 3))
        val queried = mutableListOf<Int>()
        assertEquals(TorrentLocalReport(0, 1, 2), TorrentLocalIntegrity.verify(root, parts, 9, 3, 3, {
            queried += it
            refs[it]
        }))
        assertEquals(listOf(0), queried)
        assertFalse(Files.exists(root.resolve("b")))
    }

    @Test fun virtualPaddingIsZeroAndDoesNotTouchDisk() = runBlocking {
        put("a", "ab")
        put("b", "cde")
        val parts = listOf(TorrentLocalPart("a", 0, 2), TorrentLocalPart(null, 2, 2),
            TorrentLocalPart("b", 4, 3))
        assertEquals(TorrentLocalReport(3, 0, 0), TorrentLocalIntegrity.verify(root, parts, 7, 3, 3,
            hashes("ab\u0000\u0000cde", 3)::get))
        assertEquals(setOf("a", "b"), temp.root.list()!!.toSet())
    }

    @Test fun rejectsPathTraversalAndNoFollowEvenWithinStaging() = runBlocking {
        put("real", "abcd")
        Files.createSymbolicLink(root.resolve("alias"), root.resolve("real"))
        val dir = Files.createDirectory(root.resolve("folder"))
        put("folder/file", "abcd")
        Files.createSymbolicLink(root.resolve("parentAlias"), dir)
        for (path in listOf("../outside", "/etc/hosts", "alias", "parentAlias/file")) {
            val result = runCatching { TorrentLocalIntegrity.verify(root, listOf(TorrentLocalPart(path, 0, 4)),
                4, 4, 1, hashes("abcd", 4)::get) }
            assertTrue(path, result.exceptionOrNull() is TorrentLocalCheckUnavailable)
        }
    }

    @Test fun rejectsOverflowAndInconsistentGeometryBeforeReadingAHash() = runBlocking {
        val part = TorrentLocalPart("missing", 0, 2)
        val attempts = listOf(
            Triple(Long.MAX_VALUE, 64, 1),
            Triple(2L, 1, 1),
            Triple(2L, 0, 2),
        )
        for ((bytes, pieceLength, count) in attempts) {
            val result = runCatching { TorrentLocalIntegrity.verify(root, listOf(part), bytes, pieceLength, count,
                { throw AssertionError("No hash should be read") }) }
            assertTrue(result.exceptionOrNull() is TorrentLocalCheckUnavailable)
        }
        val invalidPlan = runCatching { TorrentLocalIntegrity.verify(root, listOf(part.copy(offset = 1)), 2, 1, 2,
            { throw AssertionError("No hash should be read") }) }
        assertTrue(invalidPlan.exceptionOrNull() is TorrentLocalCheckUnavailable)
    }

    @Test fun requiresAllExpectedIdentitiesAndDoesNotTrustAnEmptyRecord() {
        val v1 = checkNotNull(TorrentIdentity.parse("btih:" + "b".repeat(40)))
        val v2 = checkNotNull(TorrentIdentity.parse("btmh:" + "c".repeat(64)))
        TorrentLocalIntegrity.requireIdentity(setOf(v1), setOf(v1, v2))
        assertTrue(runCatching { TorrentLocalIntegrity.requireIdentity(setOf(v1, v2), setOf(v1)) }
            .exceptionOrNull() is TorrentLocalCheckUnavailable)
        assertTrue(runCatching { TorrentLocalIntegrity.requireIdentity(emptySet(), setOf(v1)) }
            .exceptionOrNull() is TorrentLocalCheckUnavailable)
    }

    @Test fun cancelledScanDoesNotCreateOrAlterFiles() = runBlocking {
        val file = put("file", "abc")
        val result = runCatching {
            TorrentLocalIntegrity.verify(root, listOf(TorrentLocalPart("file", 0, 3)), 3, 1, 3,
                hashes("abc", 1)::get) { _, _ -> throw CancellationException("diálogo fechado") }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertArrayEquals("abc".toByteArray(), Files.readAllBytes(file))
    }

    @Test fun onlyPausedFailedAndNotSeedingJobsAreEligible() {
        TorrentPhase.entries.forEach { phase ->
            val job = TorrentJob("id", "Torrent", phase)
            assertEquals(phase in setOf(TorrentPhase.PAUSED, TorrentPhase.ERROR), job.canInspectLocalPieces)
            assertFalse(job.copy(seedPending = true).canInspectLocalPieces)
            assertFalse(job.copy(seedingNow = true).canInspectLocalPieces)
        }
    }
}
