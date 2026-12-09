package com.reivex.browser.downloads

import android.view.ViewGroup
import android.webkit.WebView

/** Main-thread lifetime of a single WebView, not of its tab or profile. */
internal class BrowserRendererLifetime {
    var gone: Boolean = false
        private set

    fun canUse(isCurrentView: Boolean): Boolean = !gone && isCurrentView

    fun onGone(): Boolean {
        if (gone) return false
        gone = true
        return true
    }
}

/** A view whose renderer exited cannot be paused, saved or reused. */
internal fun destroyExitedBrowserView(view: WebView) {
    (view.parent as? ViewGroup)?.removeView(view)
    view.destroy()
}
