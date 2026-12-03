package com.reivex.browser.dashboard

internal enum class DashboardShortcut(val id: String) {
    DOWNLOADS("downloads"), BROWSER("browser"), PROJECTS("projects"), GITHUB("github"),
    ACTIVITY("activity"), UPDATES("updates"), SETTINGS("settings");
}

internal class DashboardShortcuts private constructor(val visible: List<DashboardShortcut>) {
    fun encode(): String = visible.joinToString(",") { it.id }

    fun toggle(shortcut: DashboardShortcut): DashboardShortcuts =
        DashboardShortcuts(DashboardShortcut.entries.filter { if (it == shortcut) it !in visible else it in visible })

    companion object {
        fun decode(raw: String?): DashboardShortcuts {
            if (raw == null) return DashboardShortcuts(listOf(DashboardShortcut.DOWNLOADS, DashboardShortcut.BROWSER))
            val allowed = raw.take(160).split(',').toSet()
            return DashboardShortcuts(DashboardShortcut.entries.filter { it.id in allowed })
        }
    }
}
