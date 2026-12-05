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
}
