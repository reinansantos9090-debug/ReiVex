package com.reivex.browser.downloads

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHlsSegmentBodyTest {
    private fun tsPacket(counter: Int): ByteArray = ByteArray(188) { 0xff.toByte() }.apply {
        this[0] = 0x47; this[1] = 0x01; this[2] = 0x00
        this[3] = (0x10 or (counter and 15)).toByte()
    }

    private fun tsSegment(): ByteArray = tsPacket(0) + tsPacket(1) + tsPacket(2)

    @Test fun classifiesTsAndDisplacedSync() {
        assertEquals(HlsSegmentBodyKind.TS, classifyHlsSegmentBody(tsSegment()).kind)
        val displaced = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x00) + tsSegment()
        val body = classifyHlsSegmentBody(displaced)
        assertEquals(HlsSegmentBodyKind.TS_DISPLACED, body.kind)
        assertEquals(5, body.syncOffset)
        val out = sniffHlsSegmentStream(ByteArrayInputStream(displaced), expectTs = true)
            .readBytes()
        assertArrayEquals(tsSegment(), out)
    }

    @Test fun classifiesFmp4AndBlockPages() {
        val fmp4 = ByteArray(64).apply {
            this[3] = 24
            "ftyp".toByteArray().copyInto(this, 4)
        }
        assertEquals(HlsSegmentBodyKind.FMP4, classifyHlsSegmentBody(fmp4).kind)
        var switched = false
        sniffHlsSegmentStream(ByteArrayInputStream(fmp4), expectTs = true) { switched = true }
            .readBytes()
        assertTrue(switched)

        val html = "<!DOCTYPE html><html><body>blocked</body></html>".toByteArray()
        assertEquals(HlsSegmentBodyKind.HTML, classifyHlsSegmentBody(html).kind)
        val failure = assertThrows(HlsSegmentBodyFailure::class.java) {
            sniffHlsSegmentStream(ByteArrayInputStream(html), expectTs = true)
        }
        assertEquals(HlsSegmentBodyKind.HTML, failure.kind)
        assertTrue(failure.message!!.contains("página HTML"))

        val json = """{"error":"forbidden"}""".toByteArray()
        assertEquals(HlsSegmentBodyKind.JSON, classifyHlsSegmentBody(json).kind)

        val playlist = "#EXTM3U\n#EXTINF:6,\nseg.ts\n".toByteArray()
        assertEquals(HlsSegmentBodyKind.PLAYLIST, classifyHlsSegmentBody(playlist).kind)

        // CMAF fragment without init: named, not glued into a broken MP4.
        val fragment = ByteArray(64).apply {
            this[3] = 24
            "styp".toByteArray().copyInto(this, 4)
        }
        assertEquals(HlsSegmentBodyKind.FMP4_NO_INIT, classifyHlsSegmentBody(fragment).kind)
        assertThrows(HlsSegmentBodyFailure::class.java) {
            sniffHlsSegmentStream(ByteArrayInputStream(fragment), expectTs = true)
        }
    }

    @Test fun decompressesGzipSegment() {
        val compressed = ByteArrayOutputStream().also { sink ->
            GZIPOutputStream(sink).use { it.write(tsSegment()) }
        }.toByteArray()
        assertEquals(HlsSegmentBodyKind.GZIP, classifyHlsSegmentBody(compressed).kind)
        val out = sniffHlsSegmentStream(ByteArrayInputStream(compressed), expectTs = true)
            .readBytes()
        assertArrayEquals(tsSegment(), out)
    }

    @Test fun unknownBinaryOnlyRefusedWhenTsExpected() {
        val random = ByteArray(1024) { (it * 37 % 251).toByte() }
        assertEquals(HlsSegmentBodyKind.UNKNOWN, classifyHlsSegmentBody(random).kind)
        assertThrows(HlsSegmentBodyFailure::class.java) {
            sniffHlsSegmentStream(ByteArrayInputStream(random), expectTs = true)
        }
        // fMP4/DASH path: unknown binary is the demuxer's business.
        assertArrayEquals(
            random,
            sniffHlsSegmentStream(ByteArrayInputStream(random), expectTs = false).readBytes(),
        )
    }

    @Test fun emptyBodyPassesThroughToExistingEmptyCheck() {
        assertEquals(HlsSegmentBodyKind.EMPTY, classifyHlsSegmentBody(ByteArray(0)).kind)
        assertEquals(
            0,
            sniffHlsSegmentStream(ByteArrayInputStream(ByteArray(0)), expectTs = true)
                .readBytes().size,
        )
    }
}
