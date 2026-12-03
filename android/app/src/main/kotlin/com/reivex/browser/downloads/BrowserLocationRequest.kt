package com.reivex.browser.downloads

import android.webkit.GeolocationPermissions

/** The WebView receives a one-time, non-retained decision using its original origin string. */
internal class BrowserLocationRequest(
    val originalOrigin: String,
    val verifiedOrigin: String,
    val navigation: Long,
    private val callback: GeolocationPermissions.Callback,
) {
    private var finished = false

    fun finish(allow: Boolean) {
        if (finished) return
        finished = true
        callback.invoke(originalOrigin, allow, false)
    }

    // WebView already canceled this request; do not send a second answer.
    fun hide() { finished = true }
}
