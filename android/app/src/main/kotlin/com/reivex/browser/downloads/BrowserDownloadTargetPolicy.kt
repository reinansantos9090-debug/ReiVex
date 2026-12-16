package com.reivex.browser.downloads

import java.util.Locale

/** Stop weak media hints from promoting a navigation page into a download. */
internal object BrowserDownloadTargetPolicy {
    private val pageScript = Regex("(?:^|/)(?:index|landing|redirect)\\.(?:php|jsp|aspx)$")

    fun allows(
        url: String, mime: String? = null, disposition: String? = null,
        responseObserved: Boolean = false, playerConfirmed: Boolean = false, declaredAudio: Boolean = false,
    ): Boolean {
        val uri = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return false
        if (PlayerMediaCandidate.advertisementUrl(url)) return false
        val type = mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val attachment = responseObserved &&
            disposition.orEmpty().substringBefore(';').trim().equals("attachment", true)
        if (type in setOf("text/html", "application/xhtml+xml"))
            return attachment && DownloadPublicationPolicy.namedHtmlAttachment(disposition)
        if (attachment) return true
        // An observed generic binary response does not identify a file type.
        // Do not promote it to a downloadable resource without an explicit
        // attachment disposition or a stronger MIME/extension signal.
        if (responseObserved && type == "application/octet-stream") return false
        // These MIME types describe transport fragments, not independently
        // downloadable video resources. An explicit attachment remains allowed.
        if (type in setOf("video/iso.segment", "video/mp2t")) return false

        val observedFile = responseObserved && (type.startsWith("video/") || type.startsWith("audio/") ||
            type.startsWith("image/") ||
            type.contains("mpegurl") || type in setOf("application/dash+xml", "application/octet-stream",
                "application/pdf", "application/epub+zip", "application/zip") ||
            DownloadFileKind.ordinaryExtensionFromMime(type) != null)
        if (playerConfirmed || observedFile) return true
        if (DownloadSourceSelection.kind(url) in setOf(DownloadSourceSelection.Kind.DIRECT_FILE,
                DownloadSourceSelection.Kind.ORDINARY_FILE, DownloadSourceSelection.Kind.STREAM_MANIFEST)) return true
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        if (pageScript.containsMatchIn(path) || path.endsWith(".html") || path.endsWith(".htm")) return false
        // A typed <audio><source> is stronger evidence than a path like /player/track.
        return (declaredAudio && type.startsWith("audio/")) || !DownloadSourceSelection.clearlyPage(url)
    }
}
