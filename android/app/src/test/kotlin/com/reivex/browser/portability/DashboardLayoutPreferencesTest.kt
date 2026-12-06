package com.reivex.browser.portability

import android.content.Context
import com.reivex.browser.dashboard.DashboardCard
import com.reivex.browser.dashboard.DashboardShortcut
import com.reivex.browser.dashboard.DashboardShortcuts
import com.reivex.browser.dashboard.DashboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class DashboardLayoutPreferencesTest {
    @Test fun preservesLegacyShortcutsAndRestoresNewPreviewOnlyIfUnchanged() {
        val context = RuntimeEnvironment.getApplication()
        val legacy = context.getSharedPreferences("reivex_dashboard_shortcuts", Context.MODE_PRIVATE)
        legacy.edit().clear().putString("visible", "projects").commit()
        context.getSharedPreferences("reivex_dashboard", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = DashboardLayoutPreferences(context)
        val original = listOf(DashboardShortcut.PROJECTS)
        assertEquals(original, prefs.readShortcuts().visible)
        val layout = prefs.read().toggle(DashboardCard.DOWNLOADS)
        assertTrue(prefs.restore(prefs.preview(layout)))
        assertEquals(original, prefs.readShortcuts().visible)
        val incoming = DashboardPortableSettings(layout, emptyList())
        val stale = prefs.preview(incoming)
        prefs.saveShortcuts(DashboardShortcuts.decode("browser"))
        assertEquals(PortableBackupException.Reason.STALE,
            assertThrows(PortableBackupException::class.java) { prefs.restore(stale) }.reason)
        assertTrue(prefs.restore(prefs.preview(incoming)))
        assertEquals(emptyList<DashboardShortcut>(), prefs.readShortcuts().visible)
        assertEquals("projects", legacy.getString("visible", null))
    }

    @Test fun restoreChangesOnlyLayoutAndRejectsStalePreview() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("reivex_dashboard", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("unrelated", "preserve").commit()
        val normalEditor = DashboardLayoutPreferences(context)
        val backupEditor = DashboardLayoutPreferences(context)
        val defaults = DashboardLayout.decode("", "")
        val wanted = defaults.move(DashboardCard.ACTIVITY, -1).toggle(DashboardCard.UPDATES)
        val preview = backupEditor.preview(wanted)
        assertEquals(defaults, normalEditor.read())
        assertTrue(backupEditor.restore(preview))
        assertEquals(wanted, normalEditor.read())
        assertEquals("preserve", prefs.getString("unrelated", null))

        val stale = backupEditor.preview(defaults)
        val newer = wanted.toggle(DashboardCard.DOWNLOADS)
        normalEditor.save(newer)
        assertEquals(PortableBackupException.Reason.STALE,
            assertThrows(PortableBackupException::class.java) { backupEditor.restore(stale) }.reason)
        assertEquals(newer, backupEditor.read())
    }
}
