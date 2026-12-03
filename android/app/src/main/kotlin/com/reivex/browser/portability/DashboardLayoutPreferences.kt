package com.reivex.browser.portability

import android.content.Context
import android.content.SharedPreferences
import com.reivex.browser.dashboard.DashboardLayout

/** Shared boundary for normal editing and backups of the dashboard layout preferences. */
internal class DashboardLayoutPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun read(): DashboardLayout = synchronized(lock) { readLocked() }

    fun save(layout: DashboardLayout) = synchronized(lock) {
        prefs.edit().putLayout(layout).apply()
    }

    fun preview(incoming: DashboardLayout): DashboardLayoutPreview = synchronized(lock) {
        val current = readLocked()
        DashboardLayoutPreview(current, DashboardSettingsBackup.applyTo(current, incoming))
    }

    /** Reject an outdated preview before committing both layout keys as one transaction. */
    fun restore(preview: DashboardLayoutPreview): Boolean = synchronized(lock) {
        val current = readLocked()
        requirePortable(current == preview.current, PortableBackupException.Reason.STALE)
        if (current == preview.result) return@synchronized false
        val order = prefs.getString(ORDER, null)
        val hidden = prefs.getString(HIDDEN, null)
        if (!prefs.edit().putLayout(preview.result).commit()) {
            // SharedPreferences may have changed its in-memory state even on disk failure.
            prefs.edit().setOrRemove(ORDER, order).setOrRemove(HIDDEN, hidden).apply()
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
        private val lock = Any()
    }
}

internal data class DashboardLayoutPreview(val current: DashboardLayout, val result: DashboardLayout)
