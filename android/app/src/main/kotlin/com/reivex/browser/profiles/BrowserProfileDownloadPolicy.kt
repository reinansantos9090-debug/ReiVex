package com.reivex.browser.profiles

/** Browser downloads are available only when their persistent WebView profile is available. */
internal object BrowserProfileDownloadPolicy {
    fun forwardingEnabled(workspaceKey: String, profileAvailable: Boolean = true): Boolean =
        profileAvailable && (workspaceKey == DEFAULT_BROWSER_PROFILE_ID || isProfileId(workspaceKey))
}
