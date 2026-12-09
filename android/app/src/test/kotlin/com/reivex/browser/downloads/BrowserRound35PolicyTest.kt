package com.reivex.browser.downloads

import android.content.pm.ActivityInfo
import org.junit.Assert.*
import org.junit.Test

class BrowserRound35PolicyTest {
    @Test fun staleStatusUsesOldestListAndRejectsMissingOrFutureDates() {
        val now = 20 * BrowserFilterUpdatePolicy.DAY_MS
        val first = now - BrowserFilterUpdatePolicy.DAY_MS
        val recent = now - 1
        assertEquals(first, BrowserFilterUpdatePolicy.lastCompleteUpdate(listOf(recent, first), now))
        assertFalse(BrowserFilterUpdatePolicy.isStale(listOf(recent, first), now, 3))
        assertTrue(BrowserFilterUpdatePolicy.isStale(listOf(recent, first), now, 1))
        assertTrue(BrowserFilterUpdatePolicy.isStale(listOf(recent, 0), now, 3))
        assertTrue(BrowserFilterUpdatePolicy.isStale(listOf(recent, now + 1), now, 3))
        assertNull(BrowserFilterUpdatePolicy.lastCompleteUpdate(emptyList(), now))
    }

    @Test fun invalidIntervalsUseDefaultAndOffIsExplicit() {
        assertEquals(1, BrowserFilterUpdatePolicy.interval(null))
        assertEquals(1, BrowserFilterUpdatePolicy.interval("not a day"))
        assertEquals(1, BrowserFilterUpdatePolicy.interval("365"))
        assertEquals(0, BrowserFilterUpdatePolicy.interval("0"))
        assertEquals(14, BrowserFilterUpdatePolicy.interval("14"))
    }

    @Test fun orientationRequestOnlyWhenLandscapeOptedInAndRuntimeAllows() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            BrowserFullscreenPolicy.orientationRequest(landscape = true, multiWindow = false))
        assertNull(BrowserFullscreenPolicy.orientationRequest(landscape = false, multiWindow = false))
        assertNull(BrowserFullscreenPolicy.orientationRequest(landscape = true, multiWindow = true))
    }

    @Test fun favoriteFoldersAppearOnlyAtRootAndCanBeFoundBySearch() {
        val a = BrowserFavoriteFolder("a", "Trabalho")
        val b = BrowserFavoriteFolder("b", "Viagem")
        val folders = listOf(a, b)
        assertEquals(folders, BrowserFavoriteRows.leadingFolders(folders, true, false, null, ""))
        assertEquals(listOf(b), BrowserFavoriteRows.leadingFolders(folders, true, false, null, " VIA "))
        assertEquals(emptyList<BrowserFavoriteFolder>(), BrowserFavoriteRows.leadingFolders(folders, false, false, null, ""))
        assertEquals(emptyList<BrowserFavoriteFolder>(), BrowserFavoriteRows.leadingFolders(folders, true, true, null, ""))
        assertEquals(emptyList<BrowserFavoriteFolder>(), BrowserFavoriteRows.leadingFolders(folders, true, false, "", ""))
        assertEquals(emptyList<BrowserFavoriteFolder>(), BrowserFavoriteRows.leadingFolders(folders, true, false, "a", ""))
    }
}
