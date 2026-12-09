package com.reivex.browser.downloads

import android.content.Context
import android.content.SharedPreferences

internal enum class DownloadProgressDisplay(val label: String) {
    PERCENT("Percentual"), SIZE("Tamanho"), BOTH("Percentual e tamanho");

    companion object {
        fun fromStored(value: String?): DownloadProgressDisplay =
            entries.firstOrNull { it.name == value } ?: PERCENT
    }
}

internal enum class DownloadAgeFilter(val label: String, val windowMillis: Long) {
    ANY("Qualquer data", 0L),
    DAY("Últimas 24 horas", 24L * 60 * 60 * 1000),
    WEEK("Últimos 7 dias", 7L * 24 * 60 * 60 * 1000),
    MONTH("Últimos 30 dias", 30L * 24 * 60 * 60 * 1000),
}

internal class DownloadPresentationPreferences(context: Context) {
    private val store: SharedPreferences =
        context.applicationContext.getSharedPreferences("reivex.download_presentation", Context.MODE_PRIVATE)

    var showCategoryFilter: Boolean
        get() = store.readDownloadBoolean(KEY_CATEGORY_FILTER, true)
        set(value) { store.edit().putBoolean(KEY_CATEGORY_FILTER, value).apply() }

    var showAgeFilter: Boolean
        get() = store.readDownloadBoolean(KEY_AGE_FILTER, false)
        set(value) { store.edit().putBoolean(KEY_AGE_FILTER, value).apply() }

    var speedInBits: Boolean
        get() = store.readDownloadBoolean(KEY_BITS, false)
        set(value) { store.edit().putBoolean(KEY_BITS, value).apply() }

    var showEstimatedTime: Boolean
        get() = store.readDownloadBoolean(KEY_ETA, true)
        set(value) { store.edit().putBoolean(KEY_ETA, value).apply() }

    var showPlaylistPartProgress: Boolean
        get() = store.readDownloadBoolean(KEY_PARTS, true)
        set(value) { store.edit().putBoolean(KEY_PARTS, value).apply() }

    var showProgressAtBottom: Boolean
        get() = store.readDownloadBoolean(KEY_BOTTOM_PROGRESS, true)
        set(value) { store.edit().putBoolean(KEY_BOTTOM_PROGRESS, value).apply() }

    var showFullFilename: Boolean
        get() = store.readDownloadBoolean(KEY_FULL_NAME, false)
        set(value) { store.edit().putBoolean(KEY_FULL_NAME, value).apply() }

    var pullToRefresh: Boolean
        get() = store.readDownloadBoolean(KEY_PULL_REFRESH, false)
        set(value) { store.edit().putBoolean(KEY_PULL_REFRESH, value).apply() }

    var showFloatingBrowser: Boolean
        get() = store.readDownloadBoolean(KEY_FLOATING_BROWSER, false)
        set(value) { store.edit().putBoolean(KEY_FLOATING_BROWSER, value).apply() }

    var swapFloatingButtons: Boolean
        get() = store.readDownloadBoolean(KEY_SWAP_FLOATING, false)
        set(value) { store.edit().putBoolean(KEY_SWAP_FLOATING, value).apply() }

    var showQueueFromFileIcon: Boolean
        get() = store.readDownloadBoolean("file_icon_queue", false)
        set(value) { store.edit().putBoolean("file_icon_queue", value).apply() }

    var progressHeightDp: Int
        get() = store.readDownloadInt(KEY_PROGRESS_HEIGHT, 4).coerceIn(2, 12)
        set(value) { store.edit().putInt(KEY_PROGRESS_HEIGHT, value.coerceIn(2, 12)).apply() }

    var progressDisplay: DownloadProgressDisplay
        get() = DownloadProgressDisplay.fromStored(store.readDownloadString(KEY_PROGRESS_DISPLAY, null))
        set(value) { store.edit().putString(KEY_PROGRESS_DISPLAY, value.name).apply() }

    companion object {
        private const val KEY_CATEGORY_FILTER = "show_category_filter"
        private const val KEY_AGE_FILTER = "show_age_filter"
        private const val KEY_BITS = "speed_bits"
        private const val KEY_ETA = "show_eta"
        private const val KEY_PARTS = "show_playlist_part_progress"
        private const val KEY_BOTTOM_PROGRESS = "progress_bottom"
        private const val KEY_FULL_NAME = "full_filename"
        private const val KEY_PULL_REFRESH = "pull_to_refresh"
        private const val KEY_FLOATING_BROWSER = "floating_browser"
        private const val KEY_SWAP_FLOATING = "swap_floating_buttons"
        private const val KEY_PROGRESS_HEIGHT = "progress_height_dp"
        private const val KEY_PROGRESS_DISPLAY = "progress_display"
    }
}

internal fun downloadAgeMatches(createdAt: Long, filter: DownloadAgeFilter, now: Long): Boolean =
    filter == DownloadAgeFilter.ANY ||
        (createdAt > 0L && createdAt <= now && now - createdAt <= filter.windowMillis)

// Restored or legacy values may not have the type this version expects.
private inline fun <T> readDownloadPreference(fallback: T, read: () -> T): T =
    try { read() } catch (_: ClassCastException) { fallback }

internal fun SharedPreferences.readDownloadBoolean(key: String, fallback: Boolean): Boolean =
    readDownloadPreference(fallback) { getBoolean(key, fallback) }

internal fun SharedPreferences.readDownloadInt(key: String, fallback: Int): Int =
    readDownloadPreference(fallback) { getInt(key, fallback) }

internal fun SharedPreferences.readDownloadString(key: String, fallback: String?): String? =
    readDownloadPreference(fallback) { getString(key, fallback) }

internal fun SharedPreferences.readDownloadStringSet(key: String): Set<String>? =
    readDownloadPreference<Set<String>?>(null) {
        val raw: Set<*>? = getStringSet(key, null)
        raw?.filterIsInstance<String>()?.toSet()
    }
