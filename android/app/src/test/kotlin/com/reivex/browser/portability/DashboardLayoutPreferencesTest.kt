package com.reivex.browser.portability

import android.content.Context
import com.reivex.browser.dashboard.DashboardCard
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
