package com.reivex.browser.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexWindowColorPolicyTest {
    @Test fun manualThemeWinsOverSystemThemeForWindowBackdrop() {
        assertEquals(0xFFFCF9F2.toInt(), resolveReiVexWindowBackgroundColor("light", systemDark = true))
        assertEquals(0xFF131315.toInt(), resolveReiVexWindowBackgroundColor("dark", systemDark = false))
    }

    @Test fun systemThemeFollowsConfigurationAndMissingPreferenceKeepsDarkDefault() {
        assertEquals(0xFFFCF9F2.toInt(), resolveReiVexWindowBackgroundColor("system", systemDark = false))
        assertEquals(0xFF131315.toInt(), resolveReiVexWindowBackgroundColor("system", systemDark = true))
        assertEquals(0xFF131315.toInt(), resolveReiVexWindowBackgroundColor(null, systemDark = false))
    }
}
