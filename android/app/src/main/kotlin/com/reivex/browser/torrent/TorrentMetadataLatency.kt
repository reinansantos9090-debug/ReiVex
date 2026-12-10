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
        val previewLockAcquiredMs: Long? = null,
        val nativeStartMs: Long? = null,
        val nativeMetadataAlertMs: Long? = null,
        val cacheHit: Boolean = false,
    )

    private val observations = java.util.EnumSet.noneOf(TorrentMetadataSignal::class.java)
    private var requestStartNanos: Long? = null
    private var sessionStartNanos: Long? = null
    private var previewLockAcquiredMs: Long? = null
    private var nativeStartMs: Long? = null
    private var nativeMetadataAlertMs: Long? = null
    private var cacheHit = false
    private var sessionReadyMs: Long? = null
    private var discoveryStartedMs: Long? = null
    private var firstPeerObservedMs: Long? = null
    private var verifiedMetadataMs: Long? = null
    private var cleanupStartedMs: Long? = null
    private var completedMs: Long? = null

    @Synchronized
    fun beginRequest() {
        if (requestStartNanos == null) requestStartNanos = clockNanos()
    }
    @Synchronized
    fun lockAcquired() {
        if (previewLockAcquiredMs == null) previewLockAcquiredMs = elapsedMs()
    }
    @Synchronized
    fun beginSession() {
        if (sessionStartNanos == null) {
            sessionStartNanos = clockNanos()
            nativeStartMs = requestStartNanos?.let { elapsedMs() }
        }
    }
    @Synchronized
    fun metadataReceived() {
        observe(TorrentMetadataSignal.METADATA_RECEIVED)
        if (nativeMetadataAlertMs == null) nativeMetadataAlertMs = elapsedMs()
    }
    @Synchronized
    fun servedFromCache() {
        cacheHit = true
        metadataVerified()
        cleanupCompleted()
    }
    @Synchronized
    fun sessionReady() {
        observe(TorrentMetadataSignal.SESSION_READY)
        if (sessionReadyMs == null) sessionReadyMs = elapsedMs()
    }
    @Synchronized
    fun discoveryStarted() {
        observe(TorrentMetadataSignal.DISCOVERY_STARTED)
        if (discoveryStartedMs == null) discoveryStartedMs = elapsedMs()
    }
    @Synchronized
    fun observeConnectedPeers(count: Int) {
        if (count > 0) {
            observe(TorrentMetadataSignal.PEER_CONNECTED)
            if (firstPeerObservedMs == null) firstPeerObservedMs = elapsedMs()
        }
    }
    @Synchronized
    fun metadataVerified() {
        observe(TorrentMetadataSignal.METADATA_VERIFIED)
        if (verifiedMetadataMs == null) verifiedMetadataMs = elapsedMs()
    }
    @Synchronized
    fun cleanupStarted() {
        if (cleanupStartedMs == null) cleanupStartedMs = elapsedMs()
    }
    @Synchronized
    fun cleanupCompleted() {
        if (completedMs == null) completedMs = elapsedMs()
    }

    @Synchronized
    fun timings() = Timings(sessionReadyMs, discoveryStartedMs, firstPeerObservedMs, verifiedMetadataMs,
        cleanupStartedMs, completedMs, previewLockAcquiredMs, nativeStartMs, nativeMetadataAlertMs, cacheHit)

    @Synchronized
    fun observe(signal: TorrentMetadataSignal) {
        observations.add(signal)
    }

    @Synchronized
    fun diagnosis(): TorrentMetadataDiagnosis {
        val snapshot = observations.toSet()
        return TorrentMetadataDiagnosis(torrentMetadataStage(snapshot), snapshot, elapsedMs(), timings())
    }

    private fun elapsedMs() = (requestStartNanos ?: sessionStartNanos)?.let { (clockNanos() - it) / 1_000_000L }
}

/** The isolated preview still respects a stricter per-torrent setting. */
internal fun TorrentOptions.magnetPreviewConnectionLimit() = minOf(effectivePerTorrentConnections, 12)
