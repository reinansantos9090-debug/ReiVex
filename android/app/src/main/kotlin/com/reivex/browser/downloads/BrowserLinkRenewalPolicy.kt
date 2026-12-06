package com.reivex.browser.downloads

/** Reuse an existing task only when a worker is not actively using its source. */
internal object BrowserLinkRenewalPolicy {
    fun canReplace(state: String): Boolean = state == "PAUSED" || state == "ERROR"

    fun hasSameSourceAndGeneration(
        currentSignature: String, currentGeneration: Long, selectedSignature: String, selectedGeneration: Long,
    ): Boolean = currentSignature == selectedSignature && currentGeneration == selectedGeneration
}
