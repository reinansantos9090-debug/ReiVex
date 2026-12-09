package com.reivex.browser.downloads

/** Only an allowed popup can navigate the active tab; everything else is dropped silently. */
internal fun mayOpenBrowserPopup(
    sourcePage: String, currentPage: String?, target: String,
    blocked: Boolean, related: Boolean, verified: Boolean, allowed: Boolean,
): Boolean {
    if (blocked || sourcePage != currentPage || !(related || verified || allowed)) return false
    return runCatching { DownloadHttp.validateUrl(target) }.isSuccess
}

/** Explicit popup handoffs must not transmit the source path, query or fragment. */
internal fun browserPopupHeaders(sourcePage: String, target: String): Map<String, String> {
    val source = validatedBrowserPage(sourcePage)?.let { java.net.URI(it) } ?: return emptyMap()
    val destination = validatedBrowserPage(target)?.let { java.net.URI(it) } ?: return emptyMap()
    if (source.scheme.equals("https", true) && !destination.scheme.equals("https", true))
        return emptyMap()
    val origin = java.net.URI(source.scheme, null, source.host, source.port, "/", null, null).toASCIIString()
    return mapOf("Referer" to origin)
}
