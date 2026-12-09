package com.reivex.browser.downloads

import android.content.pm.ActivityInfo

internal object BrowserFilterUpdatePolicy {
    const val DAY_MS = 86_400_000L
    val intervals = listOf(0, 1, 2, 3, 7, 14, 30)

    fun interval(raw: String?): Int = raw?.toIntOrNull()?.takeIf { it in intervals } ?: 1

    /** The date of the least recently refreshed list, only when ALL sources are accounted for. */
    fun lastCompleteUpdate(stamps: List<Long>, now: Long): Long? =
        stamps.minOrNull()?.takeIf { it > 0 && stamps.all { stamp -> stamp <= now } }

    fun sourceDue(stamp: Long, now: Long, intervalDays: Int): Boolean =
        stamp <= 0 || stamp > now || now - stamp >= intervalDays * DAY_MS

    fun isStale(stamps: List<Long>, now: Long, intervalDays: Int): Boolean =
        lastCompleteUpdate(stamps, now)?.let { sourceDue(it, now, intervalDays) } ?: true
}

internal object BrowserFullscreenPolicy {
    fun orientationRequest(landscape: Boolean, multiWindow: Boolean): Int? =
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE.takeIf { landscape && !multiWindow }
}

internal data class BrowserFavoriteFolder(val id: String, val name: String)

internal object BrowserFavoriteRows {
    fun leadingFolders(
        folders: List<BrowserFavoriteFolder>,
        enabled: Boolean,
        history: Boolean,
        folderFilter: String?,
        query: String,
    ): List<BrowserFavoriteFolder> {
        if (!enabled || history || folderFilter != null) return emptyList()
        val term = query.trim()
        return if (term.isEmpty()) folders else folders.filter { it.name.contains(term, ignoreCase = true) }
    }
}
