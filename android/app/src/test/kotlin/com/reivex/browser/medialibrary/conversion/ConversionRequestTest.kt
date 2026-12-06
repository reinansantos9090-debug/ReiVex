package com.reivex.browser.medialibrary.conversion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionRequestTest {
    @Test fun rejectsNegativeStartAndEmptyOrReversedRange() {
        assertNotNull(ConversionRequest(ConversionMode.MP4, -1, 100).validationError())
        assertNotNull(ConversionRequest(ConversionMode.MP4, 100, 100).validationError())
        assertNotNull(ConversionRequest(ConversionMode.AUDIO_M4A, 200, 100).validationError())
    }

    @Test fun acceptsPositiveClipRangeAndKeepsOutputModeApplied() {
        val video = ConversionRequest(ConversionMode.MP4, 0, 5_000)
        val audio = ConversionRequest(ConversionMode.AUDIO_M4A, 1_000, 5_000)
        assertNull(video.validationError())
        assertFalse(video.removesVideo)
        assertNull(audio.validationError())
        assertTrue(audio.removesVideo)
    }

    @Test fun losslessContainerCopyValidatesWithoutTranscodeOrClip() {
        for (mode in listOf(ConversionMode.COPY_MP4, ConversionMode.COPY_MKV)) {
            val request = ConversionRequest(mode, 0L, null, videoBitrateBps = 0)
            assertTrue(mode.lossless)
            assertNull(request.validationError())
            assertFalse(request.requestsVideoReencode)
            assertFalse(request.removesVideo)
            assertNotNull(request.copy(startMs = 1_000L).validationError())
            assertNotNull(request.copy(endMs = 5_000L).validationError())
        }
        assertEquals("video/mp4", ConversionMode.COPY_MP4.mime)
        assertEquals("mp4", ConversionMode.COPY_MP4.extension)
        assertEquals("video/x-matroska", ConversionMode.COPY_MKV.mime)
        assertEquals("mkv", ConversionMode.COPY_MKV.extension)
    }

    @Test fun progressIsBoundedAndLifecycleStatesAreDistinct() {
        assertEquals(0, ConversionProgress(0).percent)
        assertEquals(100, ConversionProgress(100).percent)
        org.junit.Assert.assertNotEquals(ConversionState.Running(ConversionProgress(1)), ConversionState.Cancelled)
        org.junit.Assert.assertNotEquals(ConversionState.Succeeded("out.m4a"), ConversionState.Failed("failed"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsImpossibleProgress() {
        ConversionProgress(101)
    }
    @Test fun nullEndExportsRemainder() {
        org.junit.Assert.assertNull(ConversionRequest(ConversionMode.MP4, 1_000L, null).validationError())
    }

    @Test fun compressionPresetsCapResolutionWithoutUpscaling() {
        val small = ConversionRequest(ConversionMode.MP4, 0L, null, CompressionPreset.SMALL)
        val high = ConversionRequest(ConversionMode.MP4, 0L, null, CompressionPreset.HIGH)
        assertEquals(480, small.targetHeight(2_160))
        assertEquals(240, small.targetHeight(240))
        assertEquals(1_080, high.targetHeight(2_160))
        assertTrue(small.requestsVideoReencode)
        assertEquals(600_000, CompressionPreset.SMALL.defaultBitrateBps)
    }

    @Test fun adjustableBitrateMustBeWithinSupportedUiRange() {
        val custom = ConversionRequest(ConversionMode.MP4, 0L, null,
            preset = CompressionPreset.SMALL, videoBitrateBps = 2_250_000)
        assertEquals(2_250_000, custom.videoBitrateBps)
        assertNull(custom.validationError())
        assertNull(ConversionRequest(ConversionMode.MP4, 0L, null,
            videoBitrateBps = ConversionRequest.MIN_VIDEO_BITRATE_BPS).validationError())
        assertNull(ConversionRequest(ConversionMode.MP4, 0L, null,
            videoBitrateBps = ConversionRequest.MAX_VIDEO_BITRATE_BPS).validationError())
        assertNotNull(ConversionRequest(ConversionMode.MP4, 0L, null, videoBitrateBps = 249_999).validationError())
        assertNotNull(ConversionRequest(ConversionMode.MP4, 0L, null, videoBitrateBps = 8_000_001).validationError())
    }
}
