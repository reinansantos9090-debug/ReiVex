package com.reivex.browser.downloads

internal object BrowserThirdPartyCookies {
    const val BLOCK_PREF = "browser_block_third_party_cookies_v1"
    fun pageAcceptance(blocked: Boolean): Boolean = !blocked
    fun popupAcceptance(blocked: Boolean, named: Boolean): Boolean? =
        if (blocked) false else if (named) true else null
}
