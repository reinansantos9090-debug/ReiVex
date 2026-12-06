package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class ProgressiveContainerDetectorTest {
    @Test fun recognizesOnlyIsoBmffWhoseCompleteIndexPrecedesMediaData() {
        val ftyp = box("ftyp", byteArrayOf(0, 0, 0, 0, 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()))
        val moov = box("moov", byteArrayOf(1, 2, 3, 4))
        val mdat = box("mdat", ByteArray(12) { it.toByte() })

        assertEquals(
            ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.ISO_BMFF_FAST_START),
            ProgressiveContainerDetector.inspect(ftyp + moov + mdat, 100L),
        )
        assertEquals(
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_NOT_AT_START),
            ProgressiveContainerDetector.inspect(ftyp + mdat + moov, 100L),
        )
        assertTrue(ProgressiveContainerDetector.inspect(ftyp + moov.copyOfRange(0, 9), 100L)
            is ProgressiveMediaAssessment.WaitingForIndex)
    }

    @Test fun rejectsOversizedIndexAndUnknownContainersInsteadOfGuessingFromExtension() {
        val ftyp = box("ftyp", ByteArray(8))
        val oversizedMoov = ByteBuffer.allocate(8).putInt(ProgressiveContainerDetector.MAX_INDEX_BYTES + 1).put("moov".toByteArray()).array()

        assertEquals(
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_TOO_LARGE),
            ProgressiveContainerDetector.inspect(ftyp + oversizedMoov, 40_000_000L),
        )
        assertEquals(
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED),
            ProgressiveContainerDetector.inspect(byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x7f, 0x10, 0x30, 0x00), null),
        )
        assertEquals(
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST),
            ProgressiveContainerDetector.inspect("#EXTM3U".toByteArray(), null),
        )
    }

    @Test fun recognizesTransportStreamFromRepeatedPacketSyncBytes() {
        val fixture = ByteArray(188 * 5)
        repeat(5) { fixture[it * 188] = 0x47 }
        assertEquals(
            ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MPEG_TRANSPORT_STREAM),
            ProgressiveContainerDetector.inspect(fixture, null),
        )
        fixture[188 * 3] = 0
        assertTrue(ProgressiveContainerDetector.inspect(fixture, null)
            is ProgressiveMediaAssessment.Unsupported)

        val m2ts = ByteArray(4 + 188 * 5)
        repeat(5) { m2ts[4 + it * 188] = 0x47 }
        assertEquals(
            ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MPEG_TRANSPORT_STREAM),
            ProgressiveContainerDetector.inspect(m2ts, null),
        )
    }

    @Test fun recognizesACompleteEbmlHeaderForMatroskaStreaming() {
        val header = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x83.toByte(), 0x42, 0x86.toByte(), 0x81.toByte())
        assertEquals(
            ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MATROSKA_STREAM),
            ProgressiveContainerDetector.inspect(header, 10_000L),
        )
        assertTrue(ProgressiveContainerDetector.inspect(header.copyOfRange(0, 6), 10_000L)
            is ProgressiveMediaAssessment.WaitingForIndex)
    }

    private fun box(type: String, contents: ByteArray): ByteArray = ByteArrayOutputStream().use { output ->
        output.write(ByteBuffer.allocate(4).putInt(contents.size + 8).array())
        output.write(type.toByteArray())
        output.write(contents)
        output.toByteArray()
    }
}
