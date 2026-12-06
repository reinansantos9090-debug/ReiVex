package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardShortcutsTest {
    @Test fun missingPreferenceDefaultsButAnExplicitlyEmptyOneStaysEmpty() {
        assertEquals(listOf(DashboardShortcut.DOWNLOADS, DashboardShortcut.BROWSER), DashboardShortcuts.decode(null).visible)
        assertTrue(DashboardShortcuts.decode("").visible.isEmpty())
    }

    @Test fun unknownAndDuplicateIdsAreIgnoredAndOrderIsStable() {
        val saved = DashboardShortcuts.decode("projects,unknown,downloads,projects")
        assertEquals(listOf(DashboardShortcut.DOWNLOADS, DashboardShortcut.PROJECTS), saved.visible)
        assertEquals("downloads,projects", saved.encode())
        assertEquals("downloads", saved.toggle(DashboardShortcut.PROJECTS).encode())
    }
}
