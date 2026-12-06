package com.reivex.browser.downloads

import org.json.JSONObject

/** Reuse an existing task only when a worker is not actively using its source. */
internal object BrowserLinkRenewalPolicy {
    fun canReplace(state: String): Boolean = state == "PAUSED" || state == "ERROR"

    fun needsFreshLink(row: JSONObject): Boolean =
        downloadCardAction(row.optString("state"), row.optInt("lastHttpStatus", -1)) == DownloadCardAction.RENEW_LINK &&
            !row.optBoolean(DOWNLOAD_WEBDAV_SOURCE) && !row.hasReviewedRemoteMarker() &&
            !row.hasVerifiedMetalinkOutput() && !row.optBoolean("transferCleanupPending")

    fun hasSameSourceAndGeneration(
        currentSignature: String, currentGeneration: Long, selectedSignature: String, selectedGeneration: Long,
    ): Boolean = currentSignature == selectedSignature && currentGeneration == selectedGeneration
}
