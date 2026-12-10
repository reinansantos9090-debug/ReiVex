package com.reivex.browser.downloads

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadListCustomizationTest {
    @Test fun rowDensityKeepsCurrentDefaultAndAllowsShorterAndTallerCards() {
        assertEquals(16, DownloadRowDensity.fromStored(null).verticalPaddingDp)
        assertEquals(16, DownloadRowDensity.fromStored("removed").verticalPaddingDp)
        assertEquals(10, DownloadRowDensity.fromStored("COMPACT").verticalPaddingDp)
        assertEquals(24, DownloadRowDensity.fromStored("SPACIOUS").verticalPaddingDp)
    }

    @Test fun unknownPaletteEntriesFallBackToTheme() {
        assertEquals(DownloadRowTone.THEME, DownloadRowTone.fromStored("deleted"))
        assertEquals(DownloadRowTone.TERTIARY, DownloadRowTone.fromStored("TERTIARY"))
    }

    @Test fun themeDefaultsKeepExistingPalette() {
        val scheme = darkColorScheme()
        val palette = downloadRowPalette(scheme, emptyMap())
        assertEquals(scheme.surfaceContainerLow, palette.background)
        assertEquals(scheme.onSurface, palette.name)
        assertEquals(scheme.onSurfaceVariant, palette.info)
        assertEquals(scheme.error, palette.error)
        assertEquals(scheme.primary, palette.progress)
        assertEquals(scheme.surfaceContainerHighest, palette.track)
    }

    @Test fun customTextAndBarColorsRemainLegibleAcrossThemeAndAccentCombinations() {
        for (scheme in listOf(darkColorScheme(), lightColorScheme())) {
            for (background in DownloadRowTone.entries) {
                for (foreground in DownloadRowTone.entries) {
                    if (background == DownloadRowTone.THEME && foreground == DownloadRowTone.THEME) continue
                    val palette = downloadRowPalette(scheme, mapOf(
                        DownloadRowColorTarget.BACKGROUND to background,
                        DownloadRowColorTarget.NAME to foreground,
                        DownloadRowColorTarget.INFO to foreground,
                        DownloadRowColorTarget.PROGRESS to foreground,
                        DownloadRowColorTarget.TRACK to background,
                    ))
                    fun contrast(a: Float, b: Float) = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                    assertTrue(contrast(palette.name.luminance(), palette.background.luminance()) >= 4.5f)
                    assertTrue(contrast(palette.info.luminance(), palette.background.luminance()) >= 4.5f)
                    assertTrue(contrast(palette.progress.luminance(), palette.track.luminance()) >= 3f)
                }
            }
        }
    }

    @Test fun hiddenSizeOrSpeedDoesNotLeaveDanglingSeparators() {
        assertEquals("2 MB/s", downloadCardMetricLabel(DownloadProgressDisplay.PERCENT, "42 MB", "2 MB/s"))
        assertEquals("42 MB", downloadCardMetricLabel(DownloadProgressDisplay.BOTH, "42 MB", ""))
        assertEquals("2 MB/s", downloadCardMetricLabel(DownloadProgressDisplay.BOTH, "", "2 MB/s"))
        assertEquals("42 MB · 2 MB/s", downloadCardMetricLabel(DownloadProgressDisplay.BOTH, "42 MB", "2 MB/s"))
        assertEquals("", downloadCardMetricLabel(DownloadProgressDisplay.SIZE, "", ""))
    }

    @Test fun combinedGroupsPreserveOrderWithinEachSectionWithoutHidingCancelled() {
        val items = listOf("active-2", "complete-2", "cancelled", "active-1", "complete-1")
        val (unfinished, finished) = downloadCombinedSections(items) { it.startsWith("complete") }
        assertEquals(listOf("active-2", "cancelled", "active-1"), unfinished)
        assertEquals(listOf("complete-2", "complete-1"), finished)
    }

    @Test fun groupingDoesNotInventCompletedItems() {
        assertEquals(emptyList<String>() to emptyList<String>(), downloadCombinedSections(emptyList<String>()) { true })
        assertEquals(emptyList<String>() to listOf("finished"), downloadCombinedSections(listOf("finished")) { true })
    }
}
