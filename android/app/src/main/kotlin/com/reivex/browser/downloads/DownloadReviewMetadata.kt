package com.reivex.browser.downloads

internal data class DownloadReviewMetadata(val url: String, val headersOnly: Boolean)

internal fun planDownloadReviewMetadata(raw: String, fromBrowser: Boolean, hlsHint: Boolean): DownloadReviewMetadata? {
    val url = raw.trim()
    val uri = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return null
    val path = uri.path.orEmpty()
    val hls = hlsHint || path.endsWith(".m3u8", ignoreCase = true)
    val dash = path.endsWith(".mpd", ignoreCase = true)
    // A browser offer must not fetch a direct file body just to show its size.
    val headersOnly = !hls && (DownloadSignedLinkPolicy.avoidPrefetch(url) || (fromBrowser && !dash))
    return DownloadReviewMetadata(url, headersOnly)
}
