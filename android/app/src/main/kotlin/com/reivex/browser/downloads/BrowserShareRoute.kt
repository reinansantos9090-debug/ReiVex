package com.reivex.browser.downloads

internal object BrowserShareRoute {
    // Must match the ACTION_SEND-only alias in AndroidManifest.xml.
    const val BROWSER_SHARE_ALIAS = "com.reivex.browser.BrowserShareHandler"

    fun preferDownload(launchComponent: String?, preferenceEnabled: Boolean): Boolean =
        preferenceEnabled && launchComponent != BROWSER_SHARE_ALIAS
}
