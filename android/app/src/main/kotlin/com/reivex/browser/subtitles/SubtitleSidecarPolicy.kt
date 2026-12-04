package com.reivex.browser.subtitles

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Privacy-first subtitle helpers. This package never discovers a video's name or
 * fingerprint, makes a network request, or contacts a subtitle provider. A caller
 * must obtain a direct URL from the user before turning it into a download.
 */
object SubtitleSidecarPolicy {
    private val extensions = setOf("srt", "vtt", "ass", "ssa", "ttml")
    private val languageTag = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*")

    data class DirectSubtitle(val url: String, val outputName: String, val extension: String)

    /** Accepts only a user-supplied, direct HTTP(S) subtitle URL. */
    fun directSubtitle(url: String, videoName: String, language: String? = null): DirectSubtitle? {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > 16_384 || trimmed.any { it.code < 0x20 || it == '\\' }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
        if (uri.fragment != null) return null

        val rawSegment = uri.rawPath?.substringAfterLast('/')?.takeIf(String::isNotBlank) ?: return null
        val decodedName = runCatching {
            URLDecoder.decode(rawSegment.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrNull() ?: return null
        if (decodedName in setOf(".", "..") || decodedName.any { it.code < 0x20 || it == '/' || it == '\\' }) return null
        val extension = decodedName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension !in extensions) return null

        val safeLanguage = language?.trim()?.takeIf { it.isNotEmpty() }
        if (safeLanguage != null && !languageTag.matches(safeLanguage)) return null
        val videoBase = safeBaseName(videoName) ?: return null
        val output = buildString {
            append(videoBase)
            if (safeLanguage != null) append('.').append(safeLanguage)
            append('.').append(extension)
        }
        if (output.length > 200) return null
        return DirectSubtitle(trimmed, output, extension)
    }

    /**
     * Suggests a sidecar only for an exact video basename. The caller can use
     * this for local files and SAF display names without reading or uploading
     * their contents. `movie.en.srt` pairs with `movie.mkv`; `movie2.srt` does not.
     */
    fun isSidecarFor(videoName: String, subtitleName: String): Boolean {
        val videoBase = safeBaseName(videoName) ?: return false
        val subtitle = subtitleName.trim().substringAfterLast('/').substringAfterLast('\\')
        val ext = subtitle.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in extensions) return false
        val base = subtitle.substringBeforeLast('.', "")
        return base == videoBase || base.startsWith("$videoBase.") &&
            languageTag.matches(base.removePrefix("$videoBase."))
    }

    private fun safeBaseName(value: String): String? {
        val fileName = value.trim().substringAfterLast('/').substringAfterLast('\\')
        if (fileName.isEmpty() || fileName.length > 240 || fileName.any { it.code < 0x20 }) return null
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        return base.takeIf { it.isNotBlank() && it !in setOf(".", "..") }
    }
}
