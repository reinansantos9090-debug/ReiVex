package com.reivex.browser.downloads

import java.net.URI
import java.util.Locale

internal data class PrivateBrowserNavigationState(
    val committedUrl: String? = null,
    val currentNavigationCommitted: Boolean = false,
) {
    val hasVisibleDocument: Boolean get() = committedUrl != null

    fun mainFrameStarted() = copy(currentNavigationCommitted = false)

    fun pageCommitted(url: String) =
        if (PrivateBrowserHttpPolicy.page(url) != null) {
            copy(committedUrl = url, currentNavigationCommitted = true)
        } else {
            copy(currentNavigationCommitted = false)
        }

    fun mainFrameFailed() = copy(currentNavigationCommitted = false)

    fun shouldRunWatchdog(loading: Boolean): Boolean =
        loading && !currentNavigationCommitted

    fun showsHttpFor(home: Boolean): Boolean =
        !home && committedUrl?.let(PrivateBrowserHttpPolicy::cleartextOrigin) != null

    fun showsHttpsFor(address: String, home: Boolean): Boolean =
        !home && currentNavigationCommitted && committedUrl != null && address == committedUrl &&
            BrowserPrivacyPolicy.secureOrigin(committedUrl) != null
}

/** Only validated HTTP(S) documents stay inside the isolated WebView. */
internal object PrivateBrowserHttpPolicy {
    fun page(url: String): String? = validatedBrowserPage(url)?.takeIf {
        val port = URI(it).port
        port == -1 || port in 1..65535
    }

    fun cleartextOrigin(url: String): String? {
        val parsed = page(url)?.let(::URI) ?: return null
        if (!parsed.scheme.equals("http", true)) return null
        val port = parsed.port
        return "http://" + parsed.host.lowercase(Locale.ROOT) + if (port == -1 || port == 80) "" else ":$port"
    }

    fun preferredHttps(url: String): String? = page(url)?.takeIf { cleartextOrigin(it) != null }
        ?.let { BrowserHttpsFirstPolicy.forAppLoad(it, enabled = true, privateMode = false) }

    /** Do not convert non-GET navigations into a new GET. WebView may not call us for forms. */
    fun needsConfirmation(url: String, authorizedOrigin: String?, mainFrame: Boolean, method: String): Boolean =
        mainFrame && method.equals("GET", true) &&
            cleartextOrigin(url)?.let { it != authorizedOrigin } == true

    fun shouldReportMainFrameError(isMainFrame: Boolean, statusCode: Int, url: String): Boolean =
        isMainFrame && statusCode >= 400 && page(url) != null
}
