package com.reivex.browser.torrent

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TorrentLocalSelectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val root: Path get() = temp.root.toPath()

    @Test fun checksOnlyFullySelectedPiecesEvenAcrossAnUnavailableUnselectedPath() = runBlocking {
        val first = put("first", "abcdefg")
        val last = put("last", "uvwxyz")
        val unselected = Files.createSymbolicLink(root.resolve("unselected"), first)
        val queried = mutableListOf<Int>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val report = TorrentLocalIntegrity.verify(root, listOf(
            TorrentLocalPart("first", 0, 7),
            TorrentLocalPart("unselected", 7, 3, selected = false),
            TorrentLocalPart("last", 10, 6),
        ), 16, 4, 4, hashAt = { index ->
            queried += index
            digest(when (index) { 0 -> "abcd"; 3 -> "wxyz"; else -> error("Skipped piece requested") })
        }, onProgress = { done, total -> progress += done to total })
        assertEquals(TorrentLocalReport(2, 0, 0, 2), report)
        assertEquals(2, report.analyzed)
        assertEquals(4, report.total)
        assertEquals(listOf(0, 3), queried)
        assertEquals(0 to 4, progress.first())
        assertEquals(4 to 4, progress.last())
        assertArrayEquals("abcdefg".toByteArray(), Files.readAllBytes(first))
        assertArrayEquals("uvwxyz".toByteArray(), Files.readAllBytes(last))
        assertTrue(Files.isSymbolicLink(unselected))
    }

    @Test fun virtualPaddingIsHashableBesideSelectedBytesButPaddingAloneIsNotASelectedPiece() = runBlocking {
        put("selected", "ab")
        put("different", "hike")
        val hashed = mutableListOf<Int>()
        val report = TorrentLocalIntegrity.verify(root, listOf(
            TorrentLocalPart("selected", 0, 2),
            TorrentLocalPart(null, 2, 6), // virtual zeros: ends at piece 1
            TorrentLocalPart("not-selected", 8, 4, selected = false),
            TorrentLocalPart("missing", 12, 4),
            TorrentLocalPart("different", 16, 4),
        ), 20, 4, 5, hashAt = { index ->
            hashed += index
            digest(when (index) { 0 -> "ab\u0000\u0000"; 4 -> "bike"; else -> error("Unexamined piece requested") })
        })
        assertEquals(TorrentLocalReport(1, 1, 1, 2), report)
        assertEquals(listOf(0, 4), hashed)
        assertEquals(setOf("selected", "different"), temp.root.list()!!.toSet())
    }

    @Test fun cannotOpenEvenASelectedFileWhenItsOnlyPieceAlsoContainsUnselectedBytes() = runBlocking {
        val alias = Files.createSymbolicLink(root.resolve("selected"), root.resolve("synthetic-missing"))
        val report = TorrentLocalIntegrity.verify(root, listOf(
            TorrentLocalPart("selected", 0, 1),
            TorrentLocalPart("outside", 1, 3, selected = false),
        ), 4, 4, 1, hashAt = { error("No selected piece to hash") })
        assertEquals(TorrentLocalReport(0, 0, 0, 1), report)
        assertEquals(0, report.analyzed)
        assertTrue(Files.isSymbolicLink(alias))
    }

    @Test fun ignoresZeroLengthUnselectedPartsAtTheEdges() = runBlocking {
        put("selected", "abc")
        val report = TorrentLocalIntegrity.verify(root, listOf(
            TorrentLocalPart("zero-first", 0, 0, selected = false),
            TorrentLocalPart("selected", 0, 3),
            TorrentLocalPart("zero-last", 3, 0, selected = false),
        ), 3, 2, 2, hashAt = { digest(if (it == 0) "ab" else "c") })
        assertEquals(TorrentLocalReport(2, 0, 0), report)
    }

    @Test fun rejectsAnEmptyDataSelectionOrMisclassifiedPadding() = runBlocking {
        for (parts in listOf(
            listOf(TorrentLocalPart("nonselected", 0, 4, selected = false), TorrentLocalPart("zero", 4, 0)),
            listOf(TorrentLocalPart("selected", 0, 3), TorrentLocalPart(null, 3, 1, selected = false)),
        )) {
            val error = runCatching {
                TorrentLocalIntegrity.verify(root, parts, 4, 4, 1, hashAt = { error("Invalid plan cannot hash") })
            }.exceptionOrNull()
            assertTrue(error is TorrentLocalCheckUnavailable)
        }
    }

    private fun put(name: String, text: String) = Files.write(root.resolve(name), text.toByteArray())

    private fun digest(text: String) =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
