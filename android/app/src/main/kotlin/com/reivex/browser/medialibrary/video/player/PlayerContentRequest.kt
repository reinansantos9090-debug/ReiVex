package com.reivex.browser.medialibrary.video.player

import java.net.URI

/** A local media item at the player boundary; it carries content data, never catalog/API models. */
data class PlayerContentItem(
    val contentUri: String,
    val title: String,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val collectionKey: String? = null,
    val season: Int? = null,
    val episode: Double? = null,
)

/** Plain subtitle content metadata. Media3 types are built inside the player module. */
data class PlayerSubtitleContent(
    val contentUri: String,
    val mimeType: String,
    val language: String? = null,
    val label: String? = null,
    val isDefault: Boolean = false,
    val videoContentUri: String? = null,
)

/**
 * Content-only selection sent to the local player. URI membership, title and
 * subtitle data stay stable when an upstream local-media inventory republishes.
 */
data class PlayerContentRequest(
    val selectedContentUri: String,
    val items: List<PlayerContentItem>,
    val subtitles: List<PlayerSubtitleContent> = emptyList(),
) {
    fun normalized(): PlayerContentRequest? {
        val playable = items.asSequence()
            .filter { isLocalPlayerContentUri(it.contentUri) }
            .distinctBy { it.contentUri }
            .toList()
        val selected = playable.firstOrNull { it.contentUri == selectedContentUri } ?: return null
        if (playable.isEmpty()) return null
        return copy(
            selectedContentUri = selected.contentUri,
            items = playable,
            subtitles = subtitles.mapNotNull { subtitle ->
                val owner = subtitle.videoContentUri ?: selectedContentUri
                subtitle.copy(videoContentUri = owner).takeIf {
                    isLocalPlayerContentUri(it.contentUri) && playable.any { video -> video.contentUri == owner }
                }
            },
        )
    }
}

internal fun isLocalPlayerContentUri(value: String): Boolean {
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return false
    return uri.scheme.equals("content", ignoreCase = true) &&
        !uri.rawAuthority.isNullOrBlank() &&
        uri.rawUserInfo == null &&
        uri.rawFragment == null
}
