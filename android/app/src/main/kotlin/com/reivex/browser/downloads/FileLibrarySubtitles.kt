package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.reivex.browser.subtitles.SubtitleSidecarPolicy

private data class SubtitleScope(val scheme: String, val folder: String)
private val subtitleLanguage = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*")

private fun subtitleScope(item: DownloadItem): SubtitleScope? {
    val output = Uri.parse(item.output)
    return when (output.scheme) {
        "file" -> SubtitleScope("file", output.path?.substringBeforeLast('/') ?: return null)
        "content" -> SubtitleScope("content", output.authority + "|" + item.json.optString("destination"))
        else -> null
    }
}

internal fun completedLibrarySubtitles(
    context: Context,
    videos: List<DownloadItem>,
    entries: List<DownloadItem>,
): Map<Uri, List<MediaItem.SubtitleConfiguration>> {
    val candidates = HashMap<Pair<SubtitleScope, String>, MutableList<DownloadItem>>()
    entries.forEach { item ->
        if (normalizedLibraryExtension(item.name) !in setOf("srt", "vtt", "ass", "ssa", "ttml") ||
            item.bytes > 12L * 1024 * 1024) return@forEach
        val scope = subtitleScope(item) ?: return@forEach
        val stem = item.name.substringBeforeLast('.')
        candidates.getOrPut(scope to stem) { ArrayList() }.add(item)
        if (subtitleLanguage.matches(stem.substringAfterLast('.', ""))) {
            candidates.getOrPut(scope to stem.substringBeforeLast('.')) { ArrayList() }.add(item)
        }
    }
    if (candidates.isEmpty()) return emptyMap()
    return buildMap {
        videos.forEach { item ->
            val scope = subtitleScope(item) ?: return@forEach
            val base = item.name.substringBeforeLast('.')
            val matches = candidates[scope to base] ?: return@forEach
            val video = completedLibraryUri(context, item) ?: return@forEach
            val configs = matches.asSequence().distinctBy { it.output }
                .filter { SubtitleSidecarPolicy.isSidecarFor(item.name, it.name) }.take(12).mapNotNull { caption ->
                    val uri = completedLibraryUri(context, caption) ?: return@mapNotNull null
                    val mime = when (normalizedLibraryExtension(caption.name)) {
                        "srt" -> MimeTypes.APPLICATION_SUBRIP
                        "vtt" -> MimeTypes.TEXT_VTT
                        "ass", "ssa" -> MimeTypes.TEXT_SSA
                        "ttml" -> MimeTypes.APPLICATION_TTML
                        else -> return@mapNotNull null
                    }
                    val language = caption.name.substringBeforeLast('.').removePrefix(base).removePrefix(".")
                        .takeIf(subtitleLanguage::matches)
                    MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(mime).setLanguage(language)
                        .setLabel(caption.name).build()
                }.toList()
            if (configs.isNotEmpty()) put(video, configs)
        }
    }
}
