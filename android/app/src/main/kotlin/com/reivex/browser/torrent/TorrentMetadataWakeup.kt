package com.reivex.browser.torrent

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Only one isolated preview handle publishes. The consumer still verifies native status. */
internal class TorrentMetadataWakeup {
    private val events = Channel<Unit>(Channel.CONFLATED)
    fun notifyReceived() { events.trySend(Unit) }
    suspend fun awaitOrPoll(pollAfterMs: Long = 500L): Boolean =
        withTimeoutOrNull(pollAfterMs) { events.receive(); true } ?: false
}
