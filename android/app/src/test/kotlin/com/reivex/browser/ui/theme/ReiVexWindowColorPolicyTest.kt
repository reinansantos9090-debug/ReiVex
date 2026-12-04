package com.reivex.browser.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexWindowColorPolicyTest {
    @Test fun manualThemeWinsOverSystemThemeForWindowBackdrop() {
        assertEquals(0xFFF7F7F7.toInt(), resolveReiVexWindowBackgroundColor("light", systemDark = true))
        assertEquals(0xFF000000.toInt(), resolveReiVexWindowBackgroundColor("dark", systemDark = false))
    }

    @Test fun systemThemeFollowsConfigurationAndMissingPreferenceKeepsAmoledDefault() {
        assertEquals(0xFFF7F7F7.toInt(), resolveReiVexWindowBackgroundColor("system", systemDark = false))
        assertEquals(0xFF000000.toInt(), resolveReiVexWindowBackgroundColor("system", systemDark = true))
        assertEquals(0xFF000000.toInt(), resolveReiVexWindowBackgroundColor(null, systemDark = false))
    }
}
