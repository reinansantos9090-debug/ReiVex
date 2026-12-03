package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in Linux/JNI test using the matching native .so; not an Android emulator. */
class TorrentNativeSmokeTest {
    @Test fun verifiesPreviouslyStagedPiecesAndRejectsCorruption() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-native-torrent").toFile()
        try {
            val data = ByteArray(119_023) { (it * 11 xor (it ushr 4)).toByte() }
            val src = File(root, "source").apply { mkdir() }
            val fixture = File(src, "fixture.txt").apply { writeBytes(data) }
            val descriptor = File(root, "fixture.torrent").apply {
                writeBytes(TorrentBuilder().path(fixture).setPrivate(true).generate().entry().bencode())
            }
            val staged = File(root, "staging").apply { mkdir() }
            val stagedFile = File(staged, fixture.name).apply { writeBytes(data) }
            val metadata = File(root, "metadata")
            val options = TorrentOptions(dht = false)
            runBlocking {
                val result = withTimeout(12_000) {
                    TorrentNativeRunner.run(descriptor, "file", staged, metadata, options) {}
                }
                assertEquals(listOf(TorrentMember(fixture.name, data.size.toLong())), result.files)
                assertArrayEquals(data, stagedFile.readBytes())
                val corrupted = data.clone().apply { this[0] = (this[0].toInt() xor 0xff).toByte() }
                stagedFile.writeBytes(corrupted)
                assertNull(withTimeoutOrNull(3_000) {
                    TorrentNativeRunner.run(descriptor, "file", staged, metadata, options) {}
                })
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
