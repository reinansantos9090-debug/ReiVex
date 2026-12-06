package com.reivex.browser.torrent

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Opt-in JNI descriptor fixture only. No native session or peer/tracker traffic is started. */
class TorrentLocalSelectionNativeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun parsesOriginalV1IndicesAndSkipsPiecesTouchingAnUnselectedMember() = runBlocking {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val pieceSize = 16 * 1024
        val keep = ByteArray(pieceSize + 2) { (it * 29).toByte() }
        val skip = ByteArray(pieceSize + 2) { (it * 17).toByte() }
        val descriptor = v1Descriptor(keep, skip, pieceSize)
        val manifest = TorrentNativeRunner.descriptorManifest(descriptor)
        assertEquals(setOf("btih"), manifest.identities.map { it.algorithm }.toSet())
        val keepMember = manifest.files.single { it.path.substringAfterLast('/') == "keep" }
        val skipMember = manifest.files.single { it.path.substringAfterLast('/') == "skip" }

        val root = temp.newFolder("staged")
        val selected = root.resolve(keepMember.path).also {
            val parent = checkNotNull(it.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            it.writeBytes(keep)
        }
        val unselected = root.resolve(skipMember.path).toPath()
        Files.createSymbolicLink(unselected, selected.toPath())
        val report = TorrentNativeRunner.verifyLocalV1(
            descriptor, manifest.identities, setOf(keepMember.index), root,
        ) { _, _ -> }
        assertEquals(TorrentLocalReport(1, 0, 0, 2), report)
        assertArrayEquals(keep, selected.readBytes())
        assertTrue(Files.isSymbolicLink(unselected))

        val invalid = runCatching {
            TorrentNativeRunner.verifyLocalV1(descriptor, manifest.identities, setOf(-1), root) { _, _ -> }
        }.exceptionOrNull()
        assertTrue(invalid is TorrentLocalCheckUnavailable)
    }

    private fun v1Descriptor(keep: ByteArray, skip: ByteArray, pieceSize: Int): ByteArray {
        val payload = keep + skip
        val digests = ByteArrayOutputStream()
        for (at in payload.indices step pieceSize) {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update(payload, at, minOf(pieceSize, payload.size - at))
            digests.write(digest.digest())
        }
        val hashes = digests.toByteArray()
        return ByteArrayOutputStream().apply {
            fun ascii(value: String) = write(value.toByteArray(Charsets.US_ASCII))
            ascii("d4:infod5:filesl")
            ascii("d6:lengthi${keep.size}e4:pathl4:keepee")
            ascii("d6:lengthi${skip.size}e4:pathl4:skipee")
            ascii("e4:name5:album12:piece lengthi${pieceSize}e6:pieces${hashes.size}:")
            write(hashes)
            ascii("ee")
        }.toByteArray()
    }
}
