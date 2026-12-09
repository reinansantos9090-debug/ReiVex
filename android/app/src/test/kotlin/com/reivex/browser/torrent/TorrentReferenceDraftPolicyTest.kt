package com.reivex.browser.torrent

import java.io.ByteArrayInputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TorrentReferenceDraftPolicyTest {
    private val hash1 = "a".repeat(40)
    private val hash2 = "b".repeat(64)
    private val one = "btih:$hash1"
    private val two = "btmh:$hash2"

    private fun file(vararg rows: String) =
        ("ReiVex-Public-Torrent-References/1\n" + rows.joinToString("\n", postfix = "\n")).encodeToByteArray()

    @Test fun preservesBothHashesInOneHybridDraft() {
        val policy = TorrentReferenceDraftPolicy
        assertEquals("magnet:?xt=urn:btih:$hash1", policy.parse(file(one))!!.single().magnet)
        assertEquals("magnet:?xt=urn:btmh:1220$hash2", policy.parse(file(two))!!.single().magnet)
        val hybrid = policy.parse(file("$one $two"))!!.single()
        assertEquals("$one $two", hybrid.text)
        assertEquals("magnet:?xt=urn:btih:$hash1&xt=urn:btmh:1220$hash2", hybrid.magnet)
        assertEquals(2, policy.parse(file(one, two))!!.size)
    }

    @Test fun onlyExactCanonicalNonoverlappingRowsAreAccepted() {
        listOf(
            file(), file(two, one), file(one, one), file(one, "$one $two"),
            file("$two $one"), file("$one  $two"), file("$one "), file(" $one"), file("btih:${hash1.uppercase()}"),
            file("magnet:?xt=urn:btih:$hash1"), file("$one https://tracker.invalid"), file("btih:abc"),
            file(one, ""), file(one).dropLast(1).toByteArray(), file("$one\r"),
            file("$one\t"), byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + file(one),
            file("\u0000"), file("não"), file(one).decodeToString().replace("/1", "/2").encodeToByteArray(),
        ).forEachIndexed { index, invalid ->
            assertNull("case $index", TorrentReferenceDraftPolicy.parse(invalid))
        }
    }

    @Test fun limitsRowsAndBytesAndNeverInterpretsATruncatedStream() {
        val policy = TorrentReferenceDraftPolicy
        val rows = Array(policy.MAX_ROWS + 1) { "btih:" + it.toString(16).padStart(40, '0') }
        assertEquals(policy.MAX_ROWS, policy.parse(file(*rows.dropLast(1).toTypedArray()))!!.size)
        assertNull(policy.parse(file(*rows)))
        val overflow = ByteArray(policy.MAX_BYTES + 10)
        val input = ByteArrayInputStream(overflow)
        assertNull(policy.read(input) {})
        assertEquals(9, input.available())
    }

    @Test fun readsShortChunksAndPropagatesCancellation() {
        val bytes = file("$one $two")
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 3))
        }
        assertEquals("$one $two", TorrentReferenceDraftPolicy.read(input) {}!!.single().text)
        assertThrows(CancellationException::class.java) {
            TorrentReferenceDraftPolicy.read(ByteArrayInputStream(bytes)) { throw CancellationException() }
        }
    }
}
