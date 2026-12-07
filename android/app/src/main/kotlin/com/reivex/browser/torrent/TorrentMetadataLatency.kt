package com.reivex.browser.torrent

/** Opt-in, single-preview timings. No peer or torrent identifiers are retained. */
internal class TorrentMetadataLatency(private val clockNanos: () -> Long = System::nanoTime) {
    data class Timings(
        val sessionReadyMs: Long?,
        val discoveryStartedMs: Long?,
        /** Observed at an existing native status poll; null does not prove that no peer connected. */
        val firstPeerObservedMs: Long?,
        val verifiedMetadataMs: Long?,
        val cleanupStartedMs: Long?,
        val completedMs: Long?,
    )

    private var sessionStartNanos: Long? = null
    private var sessionReadyMs: Long? = null
    private var discoveryStartedMs: Long? = null
    private var firstPeerObservedMs: Long? = null
    private var verifiedMetadataMs: Long? = null
    private var cleanupStartedMs: Long? = null
    private var completedMs: Long? = null

    fun beginSession() {
        if (sessionStartNanos == null) sessionStartNanos = clockNanos()
    }
    fun sessionReady() {
        if (sessionReadyMs == null) sessionReadyMs = elapsedMs()
    }
    fun discoveryStarted() {
        if (discoveryStartedMs == null) discoveryStartedMs = elapsedMs()
    }
    fun observeConnectedPeers(count: Int) {
        if (count > 0 && firstPeerObservedMs == null) firstPeerObservedMs = elapsedMs()
    }
    fun metadataVerified() {
        if (verifiedMetadataMs == null) verifiedMetadataMs = elapsedMs()
    }
    fun cleanupStarted() {
        if (cleanupStartedMs == null) cleanupStartedMs = elapsedMs()
    }
    fun cleanupCompleted() {
        if (completedMs == null) completedMs = elapsedMs()
    }

    fun timings() = Timings(sessionReadyMs, discoveryStartedMs, firstPeerObservedMs, verifiedMetadataMs, cleanupStartedMs, completedMs)

    private fun elapsedMs() = sessionStartNanos?.let { (clockNanos() - it) / 1_000_000L }
}

/** The isolated preview still respects a stricter per-torrent setting. */
internal fun TorrentOptions.magnetPreviewConnectionLimit() = minOf(effectivePerTorrentConnections, 12)
