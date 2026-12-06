package com.reivex.browser.downloads

/** Only an allowed popup can navigate the active tab; everything else is dropped silently. */
internal fun mayOpenBrowserPopup(
    sourcePage: String, currentPage: String?, target: String,
    blocked: Boolean, related: Boolean, verified: Boolean, allowed: Boolean,
): Boolean {
    if (blocked || sourcePage != currentPage || !(related || verified || allowed)) return false
    return runCatching { DownloadHttp.validateUrl(target) }.isSuccess
}
