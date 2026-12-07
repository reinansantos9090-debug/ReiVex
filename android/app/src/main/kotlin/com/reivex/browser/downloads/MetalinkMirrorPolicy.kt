package com.reivex.browser.downloads

/** Selects the next approved source. Cross-source reuse requires approved piece hashes. */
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
        hasPieceHashes: Boolean = false,
        interruptedBody: Boolean = false,
    ): Int? {
        if ((bodyStarted && !hasPieceHashes) || sourceCount !in 2..MAX_SOURCES ||
            currentIndex !in 0 until sourceCount - 1 ||
            fallbackAttempts >= MAX_ALTERNATES
        ) return null

        val eligible = when {
            httpStatus == null -> connectionFailureBeforeHeaders || (hasPieceHashes && interruptedBody)
            httpStatus == 401 || httpStatus == 403 || httpStatus == 429 -> false
            httpStatus == 404 || httpStatus == 410 || httpStatus == 408 || httpStatus == 425 -> true
            httpStatus in 500..599 -> true
            else -> false
        }
        return if (eligible) currentIndex + 1 else null
    }
}
