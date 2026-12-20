package com.reivex.browser.downloads

import java.net.URL

/**
 * Reuse an existing task only when a worker is not actively using its
 * source. WAITING is between attempts, so it qualifies too: the store
 * revalidates the state inside the same mutation that swaps the source,
 * and a job claimed in the meantime (DOWNLOADING) is refused there.
 */
internal object BrowserLinkRenewalPolicy {
    fun canReplace(state: String): Boolean =
        state == "PAUSED" || state == "ERROR" || state == "WAITING"

    fun hasSameSourceAndGeneration(
        currentSignature: String, currentGeneration: Long, selectedSignature: String, selectedGeneration: Long,
    ): Boolean = currentSignature == selectedSignature && currentGeneration == selectedGeneration
}

/**
 * Hold committed bytes for conditional verification only; this is never proof of
 * identity. The next ordinary transfer must validate a 206, total, strong ETag
 * and exact negotiated resource fingerprint, or start a new representation.
 */
internal fun canHoldRenewalPrefix(
    oldUrl: String?,
    newUrl: String,
    sameAuthorizedBrowserSession: Boolean,
    bytes: Long,
    total: Long,
    validator: String?,
    resourceFingerprint: String?,
): Boolean {
    if (!sameAuthorizedBrowserSession || bytes <= 0 || bytes >= total ||
        !RangeFallbackCheckpoint.strong(validator) ||
        resourceFingerprint?.matches(Regex("[0-9a-f]{64}")) != true
    ) return false
    return runCatching {
        val old = URL(DownloadHttp.validateUrl(checkNotNull(oldUrl)).toASCIIString())
        val replacement = URL(DownloadHttp.validateUrl(newUrl).toASCIIString())
        old.protocol == "https" && DownloadHttp.sameOrigin(old, replacement)
    }.getOrDefault(false)
}
