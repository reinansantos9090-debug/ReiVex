package com.reivex.browser.downloads

/** Normal-profile tab overview layout. Private overview always uses the neutral default. */
internal enum class BrowserTabOverviewLayout { GRID, COMPACT }

internal object BrowserTabOverviewLayoutPolicy {
    private const val PREF_KEY = "browser_tab_overview_layout"
    private const val COMPACT_VALUE = "compact"

    fun decode(value: String?): BrowserTabOverviewLayout =
        if (value == COMPACT_VALUE) BrowserTabOverviewLayout.COMPACT else BrowserTabOverviewLayout.GRID

    fun encode(layout: BrowserTabOverviewLayout): String =
        if (layout == BrowserTabOverviewLayout.COMPACT) COMPACT_VALUE else "grid"

    fun forSession(saved: BrowserTabOverviewLayout, privateMode: Boolean): BrowserTabOverviewLayout =
        if (privateMode) BrowserTabOverviewLayout.GRID else saved

    fun canPersist(privateMode: Boolean): Boolean = !privateMode

    fun preferenceKey(profileId: String, privateMode: Boolean): String? =
        profileId.takeIf { it.isNotBlank() && canPersist(privateMode) }?.let { "$PREF_KEY.$it" }
}
