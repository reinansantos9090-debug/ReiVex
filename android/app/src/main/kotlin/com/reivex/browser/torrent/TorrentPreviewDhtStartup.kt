package com.reivex.browser.torrent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun TorrentOptions.waitForDhtBeforeTrackerlessPreview(magnet: TorrentMagnetInput): Boolean =
    dht && !anonymous && magnet.trackers.isEmpty() && magnet.identities.singleOrNull()?.algorithm == "btih" &&
        // Only plain name/hash fields. Native also recognizes aliases and
        // hints not modeled in the app's parser, so keep their timing intact.
        magnet.source.substringAfter('?').split('&').all { field ->
            field.substringBefore('=').let { it == "xt" || it == "dn" }
        }

/**
 * The pinned engine prioritizes a torrent's first DHT lookup on resume only
 * if the session's DHT instance already exists. Router DNS can start DHT later.
 * Stay in the caller's existing timeout and resume the one paused handle only
 * after DHT starts. Do not wait for a populated table or force extra announces.
 */
internal suspend fun resumeTorrentPreview(
    awaitDhtStartup: Boolean,
    isDhtRunning: () -> Boolean,
    checkAllowed: suspend () -> Unit,
    wait: suspend () -> Unit,
    onWaiting: () -> Unit,
    resume: () -> Unit,
) {
    var reported = false
    while (awaitDhtStartup) {
        checkAllowed()
        currentCoroutineContext().ensureActive()
        if (isDhtRunning()) break
        if (!reported) {
            reported = true
            onWaiting()
        }
        wait()
    }
    checkAllowed()
    currentCoroutineContext().ensureActive()
    resume()
}
