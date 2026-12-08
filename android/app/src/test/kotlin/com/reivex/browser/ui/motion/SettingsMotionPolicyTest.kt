package com.reivex.browser.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsMotionPolicyTest {
    @Test
    fun entryAndExitUseComplementaryFadeWindows() {
        val motion = settingsPaneMotion(back = false, platformApi = 33)
        assertEquals(300, motion.slideMillis)
        assertEquals(105, motion.fadeOutMillis)
        assertEquals(195, motion.fadeInMillis)
        assertEquals(motion.fadeOutMillis, motion.fadeInDelayMillis)
        assertEquals(motion.slideMillis, motion.fadeInDelayMillis + motion.fadeInMillis)
    }

    @Test
    fun pushAndBackReverseHorizontalDirections() {
        val push = settingsPaneMotion(back = false, platformApi = 33)
        val back = settingsPaneMotion(back = true, platformApi = 33)
        assertEquals(100, push.incomingOffset(1000))
        assertEquals(-100, push.outgoingOffset(1000))
        assertEquals(-100, back.incomingOffset(1000))
        assertEquals(100, back.outgoingOffset(1000))
        assertFalse(back.scaleOnBack)
    }

    @Test
    fun android14AndLaterUseTheSealBackMotionVariant() {
        val push = settingsPaneMotion(back = false, platformApi = 34)
        val back = settingsPaneMotion(back = true, platformApi = 34)
        assertEquals(150, push.incomingOffset(1000))
        assertEquals(-100, push.outgoingOffset(1000))
        assertEquals(-100, back.incomingOffset(1000))
        assertEquals(100, back.outgoingOffset(1000))
        assertFalse(push.scaleOnBack)
        assertTrue(back.scaleOnBack)
        assertEquals(350, back.scaleMillis)
        assertEquals(0.9f, back.backScale, 0f)
    }
}
