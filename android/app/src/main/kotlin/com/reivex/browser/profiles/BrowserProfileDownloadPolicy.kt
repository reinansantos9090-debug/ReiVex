package com.reivex.browser.profiles

/** Downloads still resolve redirect cookies through the process-default manager. */
internal object BrowserProfileDownloadPolicy {
    fun forwardingEnabled(workspaceKey: String): Boolean =
        workspaceKey == DEFAULT_BROWSER_PROFILE_ID
}
