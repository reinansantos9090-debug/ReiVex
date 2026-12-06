package com.reivex.browser.downloads

internal data class DownloadReviewMetadata(val url: String, val headersOnly: Boolean)

internal fun planDownloadReviewMetadata(raw: String, fromBrowser: Boolean, hlsHint: Boolean): DownloadReviewMetadata? {
    val url = raw.trim()
    val uri = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return null
    val path = uri.path.orEmpty()
    val hls = hlsHint || path.endsWith(".m3u8", ignoreCase = true)
    val dash = path.endsWith(".mpd", ignoreCase = true)
    // A browser offer or an explicit installable package does not need a body
    // probe just to show its size. Keep the existing generic manual fallbacks.
    val packagePath = DownloadFileKind.extension(path) in setOf("apk", "apks", "apkm", "xapk", "aab")
    val headersOnly = !hls && (packagePath || DownloadSignedLinkPolicy.avoidPrefetch(url) || (fromBrowser && !dash))
    return DownloadReviewMetadata(url, headersOnly)
}

/** An already identified file can be confirmed without waiting for optional server metadata. */
internal fun directReviewMayStartWithoutSize(raw: String): Boolean {
    val uri = runCatching { DownloadHttp.validateUrl(raw) }.getOrNull() ?: return false
    // Use the original path, not a filename supplied in a query on a landing page.
    val name = uri.path.orEmpty().substringAfterLast('/')
    return DownloadFileKind.isOrdinaryFileName(name) &&
        DownloadFileKind.extension(name) !in setOf("html", "htm", "xml", "json")
}
