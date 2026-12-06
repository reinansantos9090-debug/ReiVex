package com.reivex.browser.downloads

internal object BrowserPageFocusPolicy {
    fun canEnter(
        privateMode: Boolean,
        profileAvailable: Boolean,
        tabIsActive: Boolean,
        pageCommitted: Boolean,
        pageUrl: String?,
        loading: Boolean,
        failed: Boolean,
        videoFullscreen: Boolean,
    ): Boolean = !privateMode && profileAvailable && tabIsActive && pageCommitted &&
        !loading && !failed && !videoFullscreen &&
        // Keep the address and its transport warning visible on unencrypted pages.
        pageUrl?.let(::validatedBrowserPage)?.startsWith("https://", ignoreCase = true) == true

    fun shouldExit(
        privateMode: Boolean,
        profileChanged: Boolean,
        navigationStarted: Boolean,
        pageFailed: Boolean,
        videoFullscreen: Boolean,
    ): Boolean = privateMode || profileChanged || navigationStarted || pageFailed || videoFullscreen
}
