package com.reivex.browser.medialibrary.video

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.util.Locale
import com.reivex.browser.data.media.MediaFilenameParser

internal data class LocalVideo(
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long?,
    val season: Int?,
    val episode: Double?,
    val groupTitle: String,
    val releaseYear: Int? = null,
) {
    val isEpisode: Boolean get() = episode != null
}

internal object LocalVideoCatalog {
    private val explicitYear = Regex("""\((?:19|20)[0-9]{2}\)|\[(?:19|20)[0-9]{2}\]""")

    fun from(resolver: ContentResolver, uris: List<Uri>): List<LocalVideo> {
        return uris.asSequence()
            .filter(::isLocalReadableUri)
            .distinctBy { it.normalizeScheme().toString() }
            .mapNotNull { uri -> readOne(resolver, uri) }
            .sortedWith(compareBy<LocalVideo>({ it.groupTitle.lowercase(Locale.ROOT) }, { it.season ?: -1 }, { it.episode ?: -1 }, { it.displayName.lowercase(Locale.ROOT) }))
            .toList()
    }

    fun isLocalReadableUri(uri: Uri): Boolean =
        uri.scheme == "content" && !uri.authority.isNullOrBlank() && uri.fragment == null

    internal fun parse(displayName: String, mimeType: String?, uri: Uri, size: Long?): LocalVideo? {
        if (!looksLikeVideo(displayName, mimeType)) return null
        val parsed = MediaFilenameParser.parseVideoPath(displayName)
        val fallbackTitle = displayName.substringBeforeLast('.', displayName).trim().ifBlank { displayName }
        val title = parsed.animeTitle.takeUnless { it == "Arquivo não identificado" } ?: fallbackTitle
        val releaseYear = explicitYear.find(fallbackTitle)?.value?.drop(1)?.dropLast(1)?.toIntOrNull()
        return LocalVideo(
            uri = uri,
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = size?.takeIf { it >= 0L },
            season = parsed.season,
            episode = parsed.episodeNumber,
            groupTitle = title,
            releaseYear = releaseYear,
        )
    }

    private fun readOne(resolver: ContentResolver, uri: Uri): LocalVideo? = runCatching {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Vídeo"
        var size: Long? = null
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameColumn >= 0) cursor.getString(nameColumn)?.takeIf { it.isNotBlank() }?.let { name = it }
                val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) size = cursor.getLong(sizeColumn)
            }
        }
        parse(name, resolver.getType(uri), uri, size)
    }.getOrNull()

    private fun looksLikeVideo(name: String, mime: String?): Boolean {
        val normalized = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.startsWith("video/")) return true
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return extension in setOf("mp4", "m4v", "mkv", "mk3d", "webm", "avi", "mov", "mpeg", "mpg", "mpe", "ts", "m2ts", "mts", "3gp", "3gpp", "flv", "wmv")
    }
}

/** Only an identified title, never a path/URI, is passed to the opt-in lookup. */
internal fun onlineLookupTitle(title: String, releaseYear: Int?): String? {
    val sanitized = title.trim()
    if (sanitized.length !in 3..120 || sanitized.any { it.isISOControl() || it == '/' || it == 92.toChar() } ||
        sanitized.contains("://") || !sanitized.any(Char::isLetter)) return null
    val stripped = releaseYear?.let { year ->
        sanitized.removeSuffix(" ($year)").removeSuffix(" [$year]").removeSuffix(" $year").trim()
    } ?: sanitized
    return stripped.takeIf { it.length >= 3 && !it.equals("Arquivo não identificado", ignoreCase = true) }
}

internal fun resumePositionFor(requestedMs: Long, durationMs: Long): Long =
    if (requestedMs <= 0L || durationMs <= 0L) 0L else requestedMs.coerceIn(0L, (durationMs - 1).coerceAtLeast(0L))
