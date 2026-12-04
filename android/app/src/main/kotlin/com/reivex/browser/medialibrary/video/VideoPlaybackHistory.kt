package com.reivex.browser.medialibrary.video

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import java.security.MessageDigest
import java.util.Locale

internal class VideoPlaybackHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reivex.media.video.history.v1", Context.MODE_PRIVATE)

    fun recent(videos: List<LocalVideo>, limit: Int = 5): List<LocalVideo> {
        val ids = previous()
        if (ids.isEmpty()) return emptyList()
        val visitRank = ids.withIndex().associate { (rank, id) -> id to rank }
        // A deleted or inaccessible output disappears from history without re-opening it.
        return videos.mapNotNull { video -> visitRank[key(video.uri)]?.let { it to video } }
            .sortedBy { it.first }.take(limit).map { it.second }
    }

    fun record(uri: Uri) {
        if (!LocalVideoCatalog.isLocalReadableUri(uri)) return
        val id = key(uri)
        synchronized(lock) {
            val last = previous()
            if (last.firstOrNull() == id) return
            val updated = (listOf(id) + last.filterNot { it == id }).take(MAX_ITEMS)
            val encoded = JSONArray().apply { updated.forEach { put(it) } }
            prefs.edit().putString("recent", encoded.toString()).apply()
        }
    }

    fun migrateUri(oldUri: Uri, newUri: Uri) {
        val old = key(oldUri)
        val target = key(newUri)
        if (old == target) return
        synchronized(lock) {
            val ids = previous()
            if (old !in ids) return
            val updated = ids.map { if (it == old) target else it }.distinct()
            val encoded = JSONArray().apply { updated.forEach { put(it) } }
            prefs.edit().putString("recent", encoded.toString()).apply()
        }
    }

    private fun previous(): List<String> = runCatching {
        val encoded = JSONArray(prefs.getString("recent", "[]") ?: "[]")
        (0 until minOf(encoded.length(), MAX_ITEMS)).map { encoded.getString(it) }
            .filter { it.matches(hash) }
    }.getOrDefault(emptyList())

    private fun key(uri: Uri): String = MessageDigest.getInstance("SHA-256")
        .digest(uri.normalizeScheme().toString().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    companion object {
        private val lock = Any()
        private val hash = Regex("[0-9a-f]{64}")
        private const val MAX_ITEMS = 80
    }
}

/** No repeated episodes in the autoplay queue; manual alternatives remain in the group list. */
internal fun episodePlaybackQueue(current: LocalVideo, group: List<LocalVideo>): List<LocalVideo> {
    if (current.episode == null) return listOf(current)
    return (listOf(current) + group).asSequence().filter { it.episode != null }
        .distinctBy { (it.season ?: 1) to it.episode }
        .sortedWith(compareBy<LocalVideo>({ it.season ?: 1 }, { it.episode ?: 0.0 }))
        .toList()
}
