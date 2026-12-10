package com.reivex.browser.torrent

/** Fixed, bounded vocabulary: never contains an address, port, URI, hash or exception. */
internal enum class TorrentMetadataSignal {
    SESSION_READY, SESSION_ERROR, SESSION_START_ERROR,
    UDP_V4_BOUND, UDP_V6_BOUND, UDP_OTHER_BOUND,
    UDP_V4_BIND_FAILED, UDP_V6_BIND_FAILED, UDP_OTHER_BIND_FAILED,
    TCP_BOUND, TCP_BIND_FAILED,
    DHT_STARTUP_WAIT, DISCOVERY_STARTED, DHT_BOOTSTRAPPED, DHT_QUERY, DHT_PEERS, DHT_EMPTY_REPLY, DHT_ERROR,
    HTTP_TRACKER_ANNOUNCE, HTTP_TRACKER_REPLY, HTTP_TRACKER_ERROR,
    UDP_TRACKER_ANNOUNCE, UDP_TRACKER_REPLY, UDP_TRACKER_ERROR,
    OTHER_TRACKER_ANNOUNCE, OTHER_TRACKER_REPLY, OTHER_TRACKER_ERROR, TRACKER_PEERS,
    PEER_CONNECTED, METADATA_RECEIVED, METADATA_REJECTED, METADATA_VERIFIED,
    NATIVE_ADD_ERROR, NATIVE_STATUS_ERROR, JNI_ERROR,
}

internal enum class TorrentMetadataStage {
    SESSION_SETUP, SOCKET_BINDING, DISCOVERY, PEER_CONNECTION, METADATA_EXCHANGE,
    METADATA_VALIDATION, VERIFIED, NATIVE_ERROR,
}

/** A stage is the furthest observed evidence, not an inferred cause from missing alerts. */
internal data class TorrentMetadataDiagnosis(
    val stage: TorrentMetadataStage,
    val observations: Set<TorrentMetadataSignal>,
    val elapsedMs: Long?,
    val timings: TorrentMetadataLatency.Timings? = null,
)

internal fun torrentMetadataStage(observations: Set<TorrentMetadataSignal>): TorrentMetadataStage {
    fun seen(vararg signals: TorrentMetadataSignal) = signals.any(observations::contains)
    return when {
        seen(TorrentMetadataSignal.METADATA_VERIFIED) -> TorrentMetadataStage.VERIFIED
        seen(TorrentMetadataSignal.METADATA_RECEIVED) -> TorrentMetadataStage.METADATA_VALIDATION
        seen(TorrentMetadataSignal.JNI_ERROR, TorrentMetadataSignal.NATIVE_ADD_ERROR,
            TorrentMetadataSignal.NATIVE_STATUS_ERROR, TorrentMetadataSignal.SESSION_START_ERROR) -> TorrentMetadataStage.NATIVE_ERROR
        seen(TorrentMetadataSignal.PEER_CONNECTED, TorrentMetadataSignal.METADATA_REJECTED) -> TorrentMetadataStage.METADATA_EXCHANGE
        seen(TorrentMetadataSignal.DHT_PEERS, TorrentMetadataSignal.TRACKER_PEERS) -> TorrentMetadataStage.PEER_CONNECTION
        seen(TorrentMetadataSignal.UDP_V4_BIND_FAILED, TorrentMetadataSignal.UDP_V6_BIND_FAILED, TorrentMetadataSignal.UDP_OTHER_BIND_FAILED) &&
            !seen(TorrentMetadataSignal.UDP_V4_BOUND, TorrentMetadataSignal.UDP_V6_BOUND, TorrentMetadataSignal.UDP_OTHER_BOUND,
                TorrentMetadataSignal.DHT_BOOTSTRAPPED, TorrentMetadataSignal.DHT_EMPTY_REPLY,
                TorrentMetadataSignal.HTTP_TRACKER_REPLY, TorrentMetadataSignal.UDP_TRACKER_REPLY) ->
            TorrentMetadataStage.SOCKET_BINDING
        seen(TorrentMetadataSignal.DISCOVERY_STARTED) -> TorrentMetadataStage.DISCOVERY
        else -> TorrentMetadataStage.SESSION_SETUP
    }
}
