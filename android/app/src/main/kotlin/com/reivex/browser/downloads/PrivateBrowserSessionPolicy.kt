package com.reivex.browser.downloads

internal data class PrivateBrowserNavigationState(
    val committedUrl: String? = null,
    val currentNavigationCommitted: Boolean = false,
) {
    val hasVisibleDocument: Boolean get() = committedUrl != null

    fun mainFrameStarted() = copy(currentNavigationCommitted = false)

    fun pageCommitted(url: String) =
        if (BrowserPrivacyPolicy.secureOrigin(url) != null) {
            copy(committedUrl = url, currentNavigationCommitted = true)
        } else {
            copy(currentNavigationCommitted = false)
        }

    fun mainFrameFailed() = copy(currentNavigationCommitted = false)

    fun shouldRunWatchdog(loading: Boolean): Boolean =
        loading && !currentNavigationCommitted

    fun showsHttpsFor(address: String, home: Boolean): Boolean =
        !home && currentNavigationCommitted && committedUrl != null && address == committedUrl &&
            BrowserPrivacyPolicy.secureOrigin(committedUrl) != null
}

internal object PrivateBrowserHttpPolicy {
    fun shouldReportMainFrameError(isMainFrame: Boolean, statusCode: Int, url: String): Boolean =
        isMainFrame && statusCode >= 400 &&
            BrowserPrivacyPolicy.secureOrigin(url) != null
}
