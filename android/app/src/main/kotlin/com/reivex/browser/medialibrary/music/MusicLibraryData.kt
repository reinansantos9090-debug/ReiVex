package com.reivex.browser.medialibrary.music

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class MusicTrack(val uri: Uri, val title: String, val artist: String, val album: String) {
    val id: String get() = uri.toString()
    fun matches(query: String): Boolean = listOf(title, artist, album).any { it.contains(query.trim(), true) }
    fun mediaItem(): MediaItem = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).build())
        .build()
}

private fun leafName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
}.getOrDefault("")

internal suspend fun loadMusicTracks(context: Context, files: List<Uri>): List<MusicTrack> =
    withContext(Dispatchers.IO) {
        files.distinct().filter { it.scheme == "content" }.map { uri ->
            ensureActive()
            val name = leafName(context, uri).substringBeforeLast('.').ifBlank { "Faixa sem título" }
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    fun tag(key: Int, fallback: String) = retriever.extractMetadata(key)?.trim()
                        ?.takeIf(String::isNotBlank)?.take(256) ?: fallback
                    MusicTrack(uri, tag(MediaMetadataRetriever.METADATA_KEY_TITLE, name),
                        tag(MediaMetadataRetriever.METADATA_KEY_ARTIST, "Artista desconhecido"),
                        tag(MediaMetadataRetriever.METADATA_KEY_ALBUM, "Álbum desconhecido"))
                } finally { retriever.release() }
            }.getOrElse { MusicTrack(uri, name, "Artista desconhecido", "Álbum desconhecido") }
        }
    }

internal suspend fun embeddedMusicCover(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") return@withContext null
    runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val bytes = retriever.embeddedPicture ?: return@runCatching null
            if (bytes.size !in 1..(4 * 1024 * 1024)) return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally { retriever.release() }
    }.getOrNull()
}

internal data class LocalPlaylist(val id: String, val name: String, val tracks: List<String>)
internal data class MusicLibraryPreferences(
    val favorites: Set<String> = emptySet(),
    val playlists: List<LocalPlaylist> = emptyList(),
) {
    fun setFavorite(id: String, favorite: Boolean) = copy(favorites = if (favorite) favorites + id else favorites - id)
    fun create(name: String): MusicLibraryPreferences =
        if (name.isBlank()) this else copy(playlists = playlists + LocalPlaylist(UUID.randomUUID().toString(), name.trim().take(80), emptyList()))
    fun add(playlistId: String, trackId: String) = copy(playlists = playlists.map {
        if (it.id == playlistId && trackId !in it.tracks) it.copy(tracks = it.tracks + trackId) else it
    })
    fun remove(playlistId: String, trackId: String) = copy(playlists = playlists.map {
        if (it.id == playlistId) it.copy(tracks = it.tracks - trackId) else it
    })
}

internal class MusicLibraryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reivex.music.library.v1", Context.MODE_PRIVATE)

    fun read(): MusicLibraryPreferences = synchronized(lock) { readLocked() }

    fun update(change: (MusicLibraryPreferences) -> MusicLibraryPreferences): MusicLibraryPreferences = synchronized(lock) {
        val before = readLocked()
        val after = change(before)
        if (after != before) writeLocked(after)
        after
    }

    fun observe(onChanged: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == STATE || key == null) onChanged()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun readLocked(): MusicLibraryPreferences = runCatching {
        val root = JSONObject(prefs.getString(STATE, "{}") ?: "{}")
        val favorites = root.optJSONArray("favorites") ?: JSONArray()
        val lists = root.optJSONArray("playlists") ?: JSONArray()
        MusicLibraryPreferences(
            favorites = (0 until favorites.length()).mapNotNull { favorites.optString(it).takeIf(String::isNotBlank) }.toSet(),
            playlists = (0 until lists.length()).mapNotNull { index ->
                val row = lists.optJSONObject(index) ?: return@mapNotNull null
                val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                val name = row.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
                val tracks = row.optJSONArray("tracks") ?: JSONArray()
                LocalPlaylist(id, name, (0 until tracks.length()).mapNotNull { tracks.optString(it).takeIf(String::isNotBlank) })
            },
        )
    }.getOrDefault(MusicLibraryPreferences())

    private fun writeLocked(state: MusicLibraryPreferences) {
        val playlists = JSONArray()
        state.playlists.forEach { row ->
            playlists.put(JSONObject().put("id", row.id).put("name", row.name).put("tracks", JSONArray(row.tracks)))
        }
        prefs.edit().putString(STATE, JSONObject().put("favorites", JSONArray(state.favorites))
            .put("playlists", playlists).toString()).apply()
    }
    companion object {
        private const val STATE = "state"
        private val lock = Any()
    }
}

/** UI rows may have been drawn before a different controller changed the shared queue. */
internal fun currentMusicQueueIndex(mediaId: String, shownIndex: Int, size: Int, idAt: (Int) -> String): Int? =
    if (shownIndex in 0 until size && idAt(shownIndex) == mediaId) shownIndex
    else (0 until size).firstOrNull { idAt(it) == mediaId }
