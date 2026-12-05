package com.reivex.browser.downloads

import android.webkit.CookieManager
import android.webkit.WebView

/** Apply restrictions to a normal browsing WebView using the cookie manager for its profile. */
internal fun BrowserSiteControlRules.restrict(view: WebView, cookies: CookieManager) {
    if (blockJavaScript && view.settings.javaScriptEnabled) view.settings.javaScriptEnabled = false
    if (blockImages && view.settings.loadsImagesAutomatically) view.settings.loadsImagesAutomatically = false
    if (blockThirdPartyCookies && cookies.acceptThirdPartyCookies(view)) {
        cookies.setAcceptThirdPartyCookies(view, false)
    }
}
