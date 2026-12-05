package com.reivex.browser.offline

/** An in-memory permission to add one version from a newly opened normal browser tab. */
internal data class OfflineRefreshNavigation(
    val workspace: String,
    val parentPageId: String,
    val sourceUrl: String,
    val tabId: String,
    val articleOnly: Boolean,
) {
    fun canCapture(
        activeWorkspace: String,
        activeTabId: String,
        loadedUrl: String?,
        isNormalProfile: Boolean,
        documentIsReady: Boolean,
        captureArticleOnly: Boolean,
    ): Boolean = isNormalProfile && documentIsReady &&
        activeWorkspace == workspace && activeTabId == tabId &&
        loadedUrl == sourceUrl && captureArticleOnly == articleOnly
}
