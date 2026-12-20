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

    // Realistic TS: PES starts, adaptation stuffing, varied payload.
    private fun bigTs(packets: Int = 100): ByteArray =
        (0 until packets).fold(ByteArray(0)) { acc, i ->
            val packet = ByteArray(188) { j -> ((i * 31 + j * 17) % 251).toByte() }
            packet[0] = 0x47
            packet[1] = if (i % 10 == 0) 0x41 else 0x01
            packet[2] = 0x00
            if (i % 10 == 0) {
                packet[3] = (0x10 or (i and 15)).toByte()
                packet[4] = 0; packet[5] = 0; packet[6] = 1; packet[7] = 0xe0.toByte()
            } else {
                packet[3] = (0x30 or (i and 15)).toByte()
                packet[4] = 20
                packet[5] = 0x50
                for (j in 6..24) packet[j] = 0xff.toByte()
            }
            acc + packet
        }

    @Test fun recoversXor16MaskBehindFakePngHeader() {
        // Documented anime-CDN shape: preview clear, then fake PNG header
        // + repeating 16-byte XOR mask, no EXT-X-KEY declared.
        val mask = byteArrayOf(0x3a, 0x91.toByte(), 0x07, 0xc4.toByte(), 0x55, 0xaa.toByte(),
            0x12, 0x6e, 0xf0.toByte(), 0x2b, 0x88.toByte(), 0x41, 0x9d.toByte(), 0x03, 0x77, 0xe2.toByte())
        val plain = bigTs()
        val wrapped = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) +
            ByteArray(plain.size) { i -> (plain[i].toInt() xor mask[i % 16].toInt()).toByte() }
        assertEquals(HlsSegmentBodyKind.IMAGE_WRAPPED, classifyHlsSegmentBody(wrapped).kind)
        val out = sniffHlsSegmentStream(ByteArrayInputStream(wrapped), expectTs = true).readBytes()
        assertArrayEquals(plain, out)
    }

    @Test fun recoversSingleByteXorWithoutHeader() {
        val plain = bigTs()
        val wrapped = ByteArray(plain.size) { i -> (plain[i].toInt() xor 0x5a).toByte() }
        val out = sniffHlsSegmentStream(ByteArrayInputStream(wrapped), expectTs = true).readBytes()
        assertArrayEquals(plain, out)
    }

    @Test fun randomBinaryIsNotReversedIntoFakeTs() {
        val random = ByteArray(16384) { (it * 1103515245 ushr 13 % 251).toByte() }
        assertThrows(HlsSegmentBodyFailure::class.java) {
            sniffHlsSegmentStream(ByteArrayInputStream(random), expectTs = true)
        }
    }

    @Test fun decodesDeflateContentEncodingAndTrialZlib() {
        val plain = bigTs()
        val sink = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(sink).use { it.write(plain) }
        val compressed = sink.toByteArray()
        assertArrayEquals(plain, hlsDecodeContentEncoding(
            ByteArrayInputStream(compressed), "deflate").readBytes())
        // No header: zlib magic trial in the sniff.
        assertArrayEquals(plain, sniffHlsSegmentStream(
            ByteArrayInputStream(compressed), expectTs = true).readBytes())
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
