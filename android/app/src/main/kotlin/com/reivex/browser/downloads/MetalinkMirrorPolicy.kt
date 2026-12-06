package com.reivex.browser.downloads

/**
 * Safe sequential failover for Metalink sources.
 *
 * RFC 5854 and RFC 6249 define multiple source URIs and hashes. This queue
 * verifies a complete file SHA-256 or SHA-512, so each origin is tried from byte
 * zero and a file is never assembled from different servers. Unlike aria2's
 * piece-checksum mode, this policy has no authenticated per-piece hashes.
 * Retry-After handling remains with DownloadRetryPolicy (RFC 9110 §10.2.3).
 */
internal object MetalinkMirrorPolicy {
    const val MAX_SOURCES = 32
    const val MAX_ALTERNATES = MAX_SOURCES - 1

    fun nextSourceIndex(
        sourceCount: Int,
        currentIndex: Int,
        fallbackAttempts: Int,
        httpStatus: Int?,
        connectionFailureBeforeHeaders: Boolean,
        bodyStarted: Boolean,
    ): Int? {
        if (bodyStarted || sourceCount !in 2..MAX_SOURCES ||
            currentIndex !in 0 until sourceCount - 1 ||
            fallbackAttempts >= MAX_ALTERNATES
        ) return null

        val eligible = when {
            httpStatus == null -> connectionFailureBeforeHeaders
            httpStatus == 401 || httpStatus == 403 || httpStatus == 429 -> false
            httpStatus == 404 || httpStatus == 410 || httpStatus == 408 || httpStatus == 425 -> true
            httpStatus != null && httpStatus in 500..599 -> true
            else -> false
        }
        return if (eligible) currentIndex + 1 else null
    }
}
