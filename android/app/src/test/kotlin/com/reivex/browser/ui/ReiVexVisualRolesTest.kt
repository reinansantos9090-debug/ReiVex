package com.reivex.browser.ui

import androidx.compose.ui.graphics.Color
import com.reivex.browser.ui.theme.ReiVexTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReiVexVisualRolesTest {
    @Test fun darkCanvasAndPrimaryActionsRemainNeutral() {
        val colors = ReiVexTokens.Colors
        assertEquals(Color.Black, colors.background)
        assertEquals(Color.White, colors.onSurface)
        assertEquals(Color.White, colors.primary)
        assertNotEquals(colors.primary, colors.sectionAccent)
        assertNotEquals(colors.lightPrimary, colors.lightSectionAccent)
    }
}
