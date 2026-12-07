package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentMetadataDiagnosisTest {
    @Test fun reportsFurthestObservedPhaseWithoutTreatingMissingAlertsAsProof() {
        val latency = TorrentMetadataLatency { 0L }
        assertNull(latency.diagnosis().elapsedMs)
        latency.beginSession()
        latency.sessionReady()
        assertEquals(TorrentMetadataStage.SESSION_SETUP, latency.diagnosis().stage)
        latency.discoveryStarted()
        assertEquals(TorrentMetadataStage.DISCOVERY, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.DHT_EMPTY_REPLY)
        assertEquals(TorrentMetadataStage.DISCOVERY, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.DHT_PEERS)
        assertEquals(TorrentMetadataStage.PEER_CONNECTION, latency.diagnosis().stage)
        latency.observeConnectedPeers(1)
        assertEquals(TorrentMetadataStage.METADATA_EXCHANGE, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.METADATA_REJECTED)
        assertEquals(TorrentMetadataStage.METADATA_EXCHANGE, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.METADATA_RECEIVED)
        assertEquals(TorrentMetadataStage.METADATA_VALIDATION, latency.diagnosis().stage)
        latency.metadataVerified()
        assertEquals(TorrentMetadataStage.VERIFIED, latency.diagnosis().stage)
    }

    @Test fun partialBindFailureDoesNotOverrideWorkingFamilyOrDiscoveryEvidence() {
        val latency = TorrentMetadataLatency { 0L }
        latency.beginSession()
        latency.sessionReady()
        latency.discoveryStarted()
        latency.observe(TorrentMetadataSignal.UDP_V4_BIND_FAILED)
        assertEquals(TorrentMetadataStage.SOCKET_BINDING, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.UDP_V6_BOUND)
        assertEquals(TorrentMetadataStage.DISCOVERY, latency.diagnosis().stage)
        latency.observe(TorrentMetadataSignal.HTTP_TRACKER_REPLY)
        assertEquals(TorrentMetadataStage.DISCOVERY, latency.diagnosis().stage)
        assertTrue(TorrentMetadataSignal.UDP_V4_BIND_FAILED in latency.diagnosis().observations)
    }

    @Test fun keepsSessionErrorSignalAndBoundedDistinctObservations() {
        val latency = TorrentMetadataLatency { 0L }
        latency.beginSession()
        val prior = latency.diagnosis()
        repeat(1000) { latency.observe(TorrentMetadataSignal.SESSION_ERROR) }
        assertEquals(setOf(TorrentMetadataSignal.SESSION_ERROR), latency.diagnosis().observations)
        assertTrue(prior.observations.isEmpty())
        latency.observe(TorrentMetadataSignal.JNI_ERROR)
        assertEquals(TorrentMetadataStage.NATIVE_ERROR, latency.diagnosis().stage)
    }
}
