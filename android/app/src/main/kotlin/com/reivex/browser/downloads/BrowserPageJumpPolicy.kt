package com.reivex.browser.downloads

/** Eligibility for explicit top/bottom jumps on the active normal-profile WebView. */
internal object BrowserPageJumpPolicy {
    data class Request(val tabId: String, val pageUrl: String, val pageEpoch: Int)

    enum class Destination { TOP, BOTTOM }
    enum class Rejection {
        PRIVATE_PROFILE, INACTIVE_TAB, STALE_PAGE, NO_LIVE_WEBVIEW, HOME_OR_BLANK,
        FULLSCREEN, PAGE_LOADING, INVALID_SCROLL, ALREADY_AT_DESTINATION,
    }

    data class Context(
        val activeTabId: String,
        val activeProfileNormal: Boolean,
        val currentPageUrl: String,
        val currentPageEpoch: Int,
        val liveWebView: Boolean,
        val isHome: Boolean,
        val fullscreen: Boolean,
        val pageLoading: Boolean,
        /** Live WebView view-scroll values, sampled immediately before the explicit jump. */
        val scrollY: Int,
        val maxScrollY: Int,
    )

    data class Decision(val targetY: Int? = null, val rejection: Rejection? = null) {
        val allowed: Boolean get() = targetY != null && rejection == null
    }

    /** Call only for an explicit user command; this policy performs no scrolling or JS. */
    fun decide(request: Request, context: Context, destination: Destination): Decision {
        if (!context.activeProfileNormal) return reject(Rejection.PRIVATE_PROFILE)
        if (request.tabId.isBlank() || request.tabId != context.activeTabId) return reject(Rejection.INACTIVE_TAB)
        if (request.pageEpoch != context.currentPageEpoch || request.pageUrl != context.currentPageUrl) {
            return reject(Rejection.STALE_PAGE)
        }
        if (context.isHome || isBlankPage(context.currentPageUrl)) return reject(Rejection.HOME_OR_BLANK)
        if (!isWebPage(request.pageUrl)) return reject(Rejection.STALE_PAGE)
        if (!context.liveWebView) return reject(Rejection.NO_LIVE_WEBVIEW)
        if (context.fullscreen) return reject(Rejection.FULLSCREEN)
        if (context.pageLoading) return reject(Rejection.PAGE_LOADING)
        if (context.scrollY < 0 || context.maxScrollY < context.scrollY) return reject(Rejection.INVALID_SCROLL)
        val target = when (destination) {
            Destination.TOP -> 0
            Destination.BOTTOM -> context.maxScrollY
        }
        if (target == context.scrollY) return reject(Rejection.ALREADY_AT_DESTINATION)
        return Decision(targetY = target)
    }

    private fun isWebPage(url: String): Boolean = url.length <= MAX_URL_CHARS &&
        (url.startsWith("https://", true) || url.startsWith("http://", true)) && !url.any(Char::isISOControl)

    private fun isBlankPage(url: String): Boolean = url.equals("about:blank", ignoreCase = true) || url.isBlank()

    private fun reject(reason: Rejection) = Decision(rejection = reason)

    private const val MAX_URL_CHARS = 8_192
}
