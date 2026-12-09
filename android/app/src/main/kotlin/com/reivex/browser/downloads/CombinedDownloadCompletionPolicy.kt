package com.reivex.browser.downloads

/**
 * Process-scoped by design. No pending completion survives a restart. An admission arms
 * the live wave; the last live success may consume it after checking both durable queues.
 */
internal class CombinedDownloadCompletionPolicy {
    private var waveArmed = false

    @Synchronized
    fun started() { waveArmed = true }

    @Synchronized
    fun consumeIfIdle(allQueuesIdle: () -> Boolean): Boolean {
        if (!waveArmed || !allQueuesIdle()) return false
        waveArmed = false
        return true
    }
}

/** Unknown or malformed queue rows are never treated as proof of idle. */
internal fun httpStateBlocksCombinedCompletion(state: String): Boolean = when (state) {
    "COMPLETE", "ERROR", "CORRUPT", "CANCELLED" -> false
    else -> true
}

/** A torrent that finished downloading is terminal regardless of whether it is still seeding. */
internal fun torrentStateBlocksCombinedCompletion(phase: String): Boolean =
    when (phase) {
        "READY", "SAVED", "ERROR" -> false
        else -> true
    }
