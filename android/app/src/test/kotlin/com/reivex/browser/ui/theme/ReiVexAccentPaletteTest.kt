package com.reivex.browser.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReiVexAccentPaletteTest {
    @Test
    fun blueAccentsOnlyReplaceColorRolesThatBelongToTheAccent() {
        for ((dark, base) in listOf(true to darkColorScheme(), false to lightColorScheme())) {
            val result = reivexFixedAccentScheme(base, dark)
            assertEquals(if (dark) Color(0xFFB0C6FF) else Color(0xFF0058CB), result.primary)
            assertEquals(base.background, result.background)
            assertEquals(base.surface, result.surface)
            assertEquals(base.surfaceContainer, result.surfaceContainer)
            assertEquals(base.surfaceContainerHigh, result.surfaceContainerHigh)
            assertEquals(base.onSurface, result.onSurface)
            assertEquals(base.outline, result.outline)
            assertEquals(base.error, result.error)
        }
    }

    @Test
    fun fixedAccentsMeetTextContrastOnTheirIntendedSurfaces() {
        val themes = listOf(true to darkColorScheme(), false to lightColorScheme())
        for ((dark, base) in themes) {
            val colors = reivexFixedAccentScheme(base, dark)
            val canvas = Color(if (dark) TONAL_DARK_BACKGROUND else TONAL_LIGHT_BACKGROUND)
            val pairs = listOf(
                colors.primary to canvas,
                colors.onPrimary to colors.primary,
                colors.onPrimaryContainer to colors.primaryContainer,
                colors.onSecondary to colors.secondary,
                colors.onSecondaryContainer to colors.secondaryContainer,
                colors.onTertiary to colors.tertiary,
                colors.onTertiaryContainer to colors.tertiaryContainer,
            )
            for ((foreground, background) in pairs) {
                val luminances = listOf(foreground.luminance(), background.luminance()).sorted()
                val contrast = (luminances[1] + 0.05f) / (luminances[0] + 0.05f)
                assertTrue("Expected 4.5:1, got $contrast for $foreground on $background", contrast >= 4.5f)
            }
        }
    }
}
