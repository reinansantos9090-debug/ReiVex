package com.reivex.browser.torrent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class TorrentMetadataHandoffStatusTest {
    @Test fun reportsTheFurthestObservedStageWithoutRawErrors() = runBlocking {
        val error = runCatching {
            withTorrentPreviewDiagnosis {
                it.beginSession()
                it.observe(TorrentMetadataSignal.UDP_V4_BOUND)
                it.observe(TorrentMetadataSignal.DHT_PEERS)
                throw IOException("private fixture label that cannot be displayed")
            }
        }.exceptionOrNull() as TorrentMetadataLookupFailure
        assertEquals(TorrentMetadataStage.PEER_CONNECTION, error.diagnosis.stage)
        assertTrue(torrentHandoffLookupMessage(error).contains("conexão com pares"))
        assertTrue(torrentMetadataTechnicalSummary(error.diagnosis).contains("UDP_V4_BOUND"))
        assertFalse(torrentHandoffLookupMessage(error).contains("private fixture"))
        assertFalse(torrentMetadataTechnicalSummary(error.diagnosis).contains("private fixture"))
    }

    @Test fun distinguishesLocalPolicyAndCancellationFromFailedDiscovery() = runBlocking {
        val policy = TorrentMetadataPreflightFailure("Conecte o carregador para buscar a lista.")
        val cancelled = CancellationException()
        assertSame(policy, runCatching { withTorrentPreviewDiagnosis { throw policy } }.exceptionOrNull())
        assertSame(cancelled, runCatching { withTorrentPreviewDiagnosis { throw cancelled } }.exceptionOrNull())
        assertEquals("Conecte o carregador para buscar a lista.", torrentHandoffLookupMessage(policy))
    }

    @Test fun reportsJniFailureWithoutExposingItsMessage() = runBlocking {
        val error = runCatching { withTorrentPreviewDiagnosis { throw UnsatisfiedLinkError("private fixture") } }
            .exceptionOrNull() as TorrentMetadataLookupFailure
        assertEquals(TorrentMetadataStage.NATIVE_ERROR, error.diagnosis.stage)
        assertFalse(torrentHandoffLookupMessage(error).contains("private fixture"))
        assertFalse(torrentMetadataTechnicalSummary(error.diagnosis).contains("private fixture"))
    }
}
