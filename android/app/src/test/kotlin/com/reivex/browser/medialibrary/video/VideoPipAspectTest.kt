package com.reivex.browser.medialibrary.video

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoPipAspectTest {
    @Test fun standardAndAnamorphicVideoHaveUsablePictureInPictureRatios() {
        assertEquals(1777, videoPipAspectNumerator(1920, 1080, 1f))
        assertEquals(1777, videoPipAspectNumerator(720, 576, 64f / 45f))
    }

    @Test fun invalidOrUnusuallyShapedVideoCannotPoisonThePipAspect() {
        assertEquals(1777, videoPipAspectNumerator(0, 0, Float.NaN))
        assertEquals(1777, videoPipAspectNumerator(1920, 1080, 0f))
        assertEquals(430, videoPipAspectNumerator(250, 1920, 1f))
        assertEquals(2320, videoPipAspectNumerator(3840, 400, 1f))
    }
}
