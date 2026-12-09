package com.reivex.browser.downloads

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadMalformedPreferencesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun presentationFallsBackOnlyForMalformedFieldsAndDoesNotRewriteOnRead() {
        val raw = app.getSharedPreferences("reivex.download_presentation", Context.MODE_PRIVATE)
        raw.edit().clear().putString("show_category_filter", "false")
            .putString("progress_height_dp", "7").putBoolean("progress_display", true)
            .putBoolean("show_eta", false).commit()

        val prefs = DownloadPresentationPreferences(app)
        assertTrue(prefs.showCategoryFilter)
        assertEquals(4, prefs.progressHeightDp)
        assertEquals(DownloadProgressDisplay.PERCENT, prefs.progressDisplay)
        assertFalse(prefs.showEstimatedTime)
        assertEquals("7", raw.getString("progress_height_dp", null))

        prefs.progressHeightDp = 30
        assertEquals(12, prefs.progressHeightDp)
        assertEquals("false", raw.getString("show_category_filter", null))
    }

    @Test fun rowCustomizationPersistsWithoutRewritingLegacyValues() {
        val raw = app.getSharedPreferences("reivex.download_presentation", Context.MODE_PRIVATE)
        raw.edit().clear().putInt("row_density", 24)
            .putString("combine_queue_completed", "true").putString("row_name", "PRIMARY").commit()
        val prefs = DownloadPresentationPreferences(app)
        assertEquals(DownloadRowDensity.STANDARD, prefs.rowDensity)
        assertFalse(prefs.combineQueueAndCompleted)
        assertTrue(prefs.showSize)
        assertTrue(prefs.showSpeed)
        assertFalse(prefs.groupMenu)
        assertEquals(DownloadRowTone.PRIMARY, prefs.rowTone(DownloadRowColorTarget.NAME))
        assertEquals(24, raw.getInt("row_density", -1))
        assertEquals("true", raw.getString("combine_queue_completed", null))

        prefs.rowDensity = DownloadRowDensity.COMPACT
        prefs.combineQueueAndCompleted = true
        prefs.showSize = false
        prefs.showSpeed = false
        prefs.groupMenu = true
        prefs.setRowTone(DownloadRowColorTarget.BACKGROUND, DownloadRowTone.TERTIARY)

        val reloaded = DownloadPresentationPreferences(app)
        assertEquals(DownloadRowDensity.COMPACT, reloaded.rowDensity)
        assertTrue(reloaded.combineQueueAndCompleted)
        assertFalse(reloaded.showSize)
        assertFalse(reloaded.showSpeed)
        assertTrue(reloaded.groupMenu)
        assertEquals(DownloadRowTone.PRIMARY, reloaded.rowTone(DownloadRowColorTarget.NAME))
        assertEquals(DownloadRowTone.TERTIARY, reloaded.rowTone(DownloadRowColorTarget.BACKGROUND))
    }

    @Test fun advancedFallsBackWithoutOptingInAndRetainsExistingFilterNormalization() {
        val prefs = DownloadAdvancedPreferences(app)
        prefs.store.edit().clear().putString("visible_filters", "FAILED")
            .putString("show_count", "false").putInt("screen", 1)
            .putString("auto_zip_enabled", "true").putBoolean("file_opener", true)
            .putString("schedule_minutes", "60").putBoolean("okhttp", true).commit()

        assertEquals(setOf(AdvancedDownloadFilter.ALL, AdvancedDownloadFilter.PENDING,
            AdvancedDownloadFilter.COMPLETE), prefs.filters)
        assertTrue(prefs.enabled(AdvancedDownloadFlag.SHOW_COUNT))
        assertFalse(prefs.enabled(AdvancedDownloadFlag.SCREEN))
        assertFalse(prefs.automaticZipEnabled)
        assertNull(prefs.defaultOpener)
        assertEquals(0, prefs.scheduleMinutes)
        assertTrue(prefs.enabled(AdvancedDownloadFlag.OKHTTP))
        assertEquals("true", prefs.store.getString("auto_zip_enabled", null))

        prefs.filters = emptySet()
        assertEquals(setOf(AdvancedDownloadFilter.ALL), prefs.filters)
        prefs.filters = setOf(AdvancedDownloadFilter.FAILED)
        assertEquals(setOf(AdvancedDownloadFilter.FAILED), prefs.filters)
    }
}
