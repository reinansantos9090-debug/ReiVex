package com.reivex.browser.medialibrary.video

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Stable default ordering for the library host; this preference never sorts playback history. */
internal enum class VideoLibrarySortOrder(val key: String, val label: String) {
    NAME("name", "Nome"),
    RECENT("recent", "Mais recentes"),
    LARGEST("largest", "Maior tamanho"),
}

internal data class VideoContinueWatchingPreferences(
    val enabled: Boolean = true,
    val limit: Int = 10,
)

/**
 * Preferences for the local file list.
 * Keys are isolated in `reivex.video.library.preferences.v1` so clearing thumbnails never touches them.
 */
internal class VideoLibraryPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    var thumbnailsEnabled: Boolean
        get() = prefs.getBoolean(KEY_THUMBNAILS_ENABLED, true)
        set(value) { prefs.edit().putBoolean(KEY_THUMBNAILS_ENABLED, value).apply() }

    var defaultSortOrder: VideoLibrarySortOrder
        get() = VideoLibrarySortOrder.entries.firstOrNull { it.key == prefs.getString(KEY_SORT_ORDER, null) }
            ?: VideoLibrarySortOrder.NAME
        set(value) { prefs.edit().putString(KEY_SORT_ORDER, value.key).apply() }


    fun continueWatching(): VideoContinueWatchingPreferences = VideoContinueWatchingPreferences(
        enabled = prefs.getBoolean(KEY_CONTINUE_ENABLED, true),
        limit = prefs.getInt(KEY_CONTINUE_LIMIT, 10).coerceIn(MIN_CONTINUE_LIMIT, MAX_CONTINUE_LIMIT),
    )

    fun setContinueWatching(value: VideoContinueWatchingPreferences) {
        prefs.edit()
            .putBoolean(KEY_CONTINUE_ENABLED, value.enabled)
            .putInt(KEY_CONTINUE_LIMIT, value.limit.coerceIn(MIN_CONTINUE_LIMIT, MAX_CONTINUE_LIMIT))
            .apply()
    }

    companion object {
        internal const val PREFERENCES = "reivex.video.library.preferences.v1"
        internal const val KEY_THUMBNAILS_ENABLED = "thumbnails_enabled"
        internal const val KEY_SORT_ORDER = "default_sort_order"
        internal const val KEY_CONTINUE_ENABLED = "continue_watching_enabled"
        internal const val KEY_CONTINUE_LIMIT = "continue_watching_limit"
        const val MIN_CONTINUE_LIMIT = 1
        const val MAX_CONTINUE_LIMIT = 20
    }
}

/** In-memory thumbnails extracted exclusively from local video files. */
internal object VideoLibraryImageCache {
    suspend fun sizeBytes(): Long = withContext(Dispatchers.IO) { LocalVideoThumbnails.cacheSizeBytes() }
    suspend fun clear(): Long = withContext(Dispatchers.IO) { LocalVideoThumbnails.clearCache() }
}
