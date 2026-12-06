package com.reivex.browser.torrent

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TorrentMagnetSelectionTest {
    private val v1 = TorrentIdentity("btih", "a".repeat(40))
    private val v2 = TorrentIdentity("btmh", "b".repeat(64))
    private val magnet = requireNotNull(torrentMagnetInput("magnet:?xt=urn:btih:${v1.hex}"))
    private val other = requireNotNull(torrentMagnetInput("magnet:?xt=urn:btih:" + "0".repeat(40)))
    private val files = listOf(
        TorrentMember("test/first.txt", 4, index = 0),
        TorrentMember("test/second.txt", 9, index = 2, fileOffset = 16384),
    )
    private val identities = setOf(v1, v2)
    private val revision = torrentMagnetRevision(identities, files)
    private val manifest = TorrentManifest("test", files, identities, revision)

    @Test fun preservesNativeIndexWhenPaddingIsNotDisplayed() {
        val result = reviewTorrentMagnetSelection(magnet, manifest, setOf(2), setOf(2))
        assertEquals(setOf(2), result.indices)
        assertEquals(setOf(2), result.highPriority)
        assertEquals(identities, result.identities)
        assertEquals(revision, result.revision)
        assertThrows(IllegalArgumentException::class.java) {
            reviewTorrentMagnetSelection(magnet, manifest, setOf(1), emptySet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            reviewTorrentMagnetSelection(magnet, manifest, setOf(2), setOf(0))
        }
    }

    @Test fun rejectsAnotherMagnetOrChangedMetadataBeforeSelection() {
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            reviewTorrentMagnetSelection(other, manifest, setOf(2), emptySet())
        }
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            verifyTorrentMagnetSelection(magnet, identities, files.reversed(), revision)
        }
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            verifyTorrentMagnetSelection(magnet, identities,
                listOf(files[0], files[1].copy(fileOffset = 123)), revision)
        }
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            verifyTorrentMagnetSelection(magnet, setOf(v1), files, revision)
        }
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            verifyTorrentMagnetSelection(magnet, identities, files, null)
        }
    }

    @Test fun mismatchedPersistedSelectionFieldsFailBeforeNativeSession() {
        val directory = Files.createTempDirectory("reivex-magnet-test-").toFile()
        try {
            val source = File(directory, "source").apply { writeText(magnet.source) }
            for ((selection, savedRevision) in listOf(setOf(2) to null, null to revision, setOf(2) to "invalid")) {
                assertThrows(TorrentMagnetSelectionChanged::class.java) {
                    runBlocking {
                        TorrentNativeRunner.run(source, "magnet", File(directory, "data"),
                            File(directory, "metadata"), TorrentOptions(dht = false),
                            selectedFiles = selection, expectedMagnetRevision = savedRevision,
                            startSession = { _, _ -> error("Must reject an unsafe selection before native start") },
                        ) {}
                    }
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun canonicalBinaryRevisionHandlesOrderAndStructuralChanges() {
        assertEquals(revision, torrentMagnetRevision(linkedSetOf(v2, v1), files))
        assertNotEquals(revision, torrentMagnetRevision(identities, files.reversed()))
        val duplicate = listOf(files[0], files[1].copy(index = 0))
        assertThrows(TorrentMagnetSelectionChanged::class.java) {
            verifyTorrentMagnetSelection(magnet, identities, duplicate, torrentMagnetRevision(identities, duplicate))
        }
    }
}
