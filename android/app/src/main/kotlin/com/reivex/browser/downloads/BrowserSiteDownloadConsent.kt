package com.reivex.browser.downloads

/** Scoped to the exact browser page that was showing when an untrusted media hint arrived. */
internal data class BrowserSiteDownloadConsent(val page: String, val navigation: Int) {
    fun stillOnPage(current: String?, generation: Int, foreground: Boolean): Boolean =
        foreground && generation == navigation && current == page && validatedBrowserPage(page) != null
}

/** Browser offers may display supplied metadata, but only a native action permits probing. */
internal fun canProbeDownloadMetadata(automatic: Boolean, approvedUrl: String?, currentUrl: String): Boolean =
    automatic || (approvedUrl != null && approvedUrl == currentUrl.trim())
