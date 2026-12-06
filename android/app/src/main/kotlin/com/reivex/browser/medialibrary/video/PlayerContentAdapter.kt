package com.reivex.browser.medialibrary.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import com.reivex.browser.medialibrary.video.player.PlayerContentItem
import com.reivex.browser.medialibrary.video.player.PlayerContentRequest
import com.reivex.browser.medialibrary.video.player.PlayerSubtitleContent
import java.util.Locale

/** Converts existing local-library rows into the player-owned, content-only request contract. */
internal fun createPlayerContentRequest(
    current: LocalVideo,
    playlist: List<LocalVideo>,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>>,
): PlayerContentRequest {
    val items = playlist.map { video ->
        PlayerContentItem(
            contentUri = video.uri.toString(),
            title = video.displayName,
            mimeType = video.mimeType,
            sizeBytes = video.sizeBytes,
            collectionKey = video.groupTitle,
            season = video.season,
            episode = video.episode,
        )
    }
    val captions = subtitles.flatMap { (owner, tracks) ->
        tracks.mapNotNull { track ->
            val mime = track.mimeType ?: return@mapNotNull null
            PlayerSubtitleContent(track.uri.toString(), mime, track.language, track.label,
                track.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, owner.toString())
        }
    }
    return PlayerContentRequest(current.uri.toString(), items, captions)
}

internal fun PlayerContentItem.toLocalVideo(): LocalVideo {
    val uri = Uri.parse(contentUri).normalizeScheme()
    val safeTitle = title.trim().ifBlank { uri.lastPathSegment?.substringAfterLast('/') ?: "Vídeo" }
    return LocalVideo(
        uri = uri,
        displayName = safeTitle,
        mimeType = mimeType?.substringBefore(';')?.takeIf { it.startsWith("video/") },
        sizeBytes = sizeBytes?.takeIf { it >= 0L },
        season = season,
        episode = episode,
        groupTitle = collectionKey?.trim()?.takeIf { it.isNotEmpty() } ?: safeTitle,
    )
}

internal fun PlayerSubtitleContent.toMedia3Configuration(): MediaItem.SubtitleConfiguration? {
    if (Uri.parse(contentUri).normalizeScheme().scheme != "content") return null
    val mime = mimeType.trim().lowercase(Locale.ROOT)
    if (mime !in setOf(
            "application/x-subrip",
            "text/x-ssa",
            "text/vtt",
            "application/pgs",
            "application/ttml+xml",
        )
    ) return null
    val builder = MediaItem.SubtitleConfiguration.Builder(Uri.parse(contentUri).normalizeScheme())
        .setMimeType(mime)
        .setLanguage(language?.trim()?.takeIf { it.isNotEmpty() })
        .setLabel(label?.trim()?.takeIf { it.isNotEmpty() })
    if (isDefault) builder.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
    return builder.build()
}
