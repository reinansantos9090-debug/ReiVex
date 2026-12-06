package com.reivex.browser.portability

import android.content.Context
import android.content.SharedPreferences
import com.reivex.browser.dashboard.DashboardShortcut
import com.reivex.browser.dashboard.DashboardShortcuts
import com.reivex.browser.dashboard.DashboardLayout

/** Shared boundary for normal editing and backups of the dashboard layout preferences. */
internal class DashboardLayoutPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val legacyShortcuts = context.applicationContext
        .getSharedPreferences("reivex_dashboard_shortcuts", Context.MODE_PRIVATE)

    private fun readShortcutsLocked() = DashboardShortcuts.decode(
        prefs.getString(SHORTCUTS, null) ?: legacyShortcuts.getString("visible", null),
    )

    fun readShortcuts(): DashboardShortcuts = synchronized(lock) { readShortcutsLocked() }

    fun saveShortcuts(shortcuts: DashboardShortcuts) = synchronized(lock) {
        prefs.edit().putString(SHORTCUTS, shortcuts.encode()).apply()
    }

    fun snapshot(): DashboardPortableSettings = synchronized(lock) {
        DashboardPortableSettings(readLocked(), readShortcutsLocked().visible)
    }

    fun read(): DashboardLayout = synchronized(lock) { readLocked() }

    fun save(layout: DashboardLayout) = synchronized(lock) {
        prefs.edit().putLayout(layout).apply()
    }

    fun preview(incoming: DashboardLayout): DashboardLayoutPreview =
        preview(DashboardPortableSettings(incoming))

    fun preview(incoming: DashboardPortableSettings): DashboardLayoutPreview = synchronized(lock) {
        val current = readLocked()
        val shortcuts = incoming.shortcuts?.let { readShortcutsLocked().visible }
        val restored = incoming.shortcuts?.let { ids ->
            // Canonicalize in the launcher’s stable order before comparing or writing.
            DashboardShortcuts.decode(ids.joinToString(",") { it.id }).visible
        }
        DashboardLayoutPreview(current, DashboardSettingsBackup.applyTo(current, incoming.layout), shortcuts, restored)
    }

    /** Reject stale previews and commit layout and any v2 shortcuts in one preference transaction. */
    fun restore(preview: DashboardLayoutPreview): Boolean = synchronized(lock) {
        val current = readLocked()
        requirePortable(current == preview.current &&
            (preview.currentShortcuts == null || readShortcutsLocked().visible == preview.currentShortcuts),
            PortableBackupException.Reason.STALE)
        if (!preview.changed) return@synchronized false
        val order = prefs.getString(ORDER, null)
        val hidden = prefs.getString(HIDDEN, null)
        val shortcuts = prefs.getString(SHORTCUTS, null)
        val editor = prefs.edit().putLayout(preview.result)
        preview.resultShortcuts?.let { editor.putString(SHORTCUTS, it.joinToString(",") { shortcut -> shortcut.id }) }
        if (!editor.commit()) {
            prefs.edit().setOrRemove(ORDER, order).setOrRemove(HIDDEN, hidden).setOrRemove(SHORTCUTS, shortcuts).apply()
            error("Could not persist restored dashboard layout")
        }
        true
    }

    private fun readLocked() = DashboardLayout.decode(
        prefs.getString(ORDER, "").orEmpty(), prefs.getString(HIDDEN, "").orEmpty(),
    )

    private fun SharedPreferences.Editor.putLayout(layout: DashboardLayout) =
        putString(ORDER, layout.encodeOrder()).putString(HIDDEN, layout.encodeHidden())

    private fun SharedPreferences.Editor.setOrRemove(key: String, value: String?) =
        if (value == null) remove(key) else putString(key, value)

    companion object {
        private const val FILE = "reivex_dashboard"
        private const val ORDER = "order"
        private const val HIDDEN = "hidden"
        private const val SHORTCUTS = "visible_shortcuts"
        private val lock = Any()
    }
}

internal data class DashboardLayoutPreview(
    val current: DashboardLayout,
    val result: DashboardLayout,
    val currentShortcuts: List<DashboardShortcut>?,
    val resultShortcuts: List<DashboardShortcut>?,
) {
    val changed get() = current != result || currentShortcuts != resultShortcuts
}
