package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.io.IOException

class DownloadFailureMessageTest {
    @Test fun noBytesDueToDnsIsNotCalledSizeCalculation() {
        val text=DownloadFailureMessage.pending(UnknownHostException("cdn"),
            DownloadFailureMessage.Phase.CONNECTION,4,0)
        assertTrue(text.contains("DNS"))
        assertTrue(text.contains("Ainda não recebi dados"))
        assertTrue(text.contains("nova tentativa"))
        assertFalse(text.contains("tamanho"))
    }
    @Test fun aDnsLookupFailureRemainsRetryableAndIdentifiesTheFailedHopWithoutSecrets() {
        val raw = UnknownHostException("unlisted.internal")
        val first = DownloadDnsLookupFailure(afterRedirect = false, cause = raw)
        val redirected = DownloadDnsLookupFailure(afterRedirect = true, cause = raw)
        assertTrue(redirected is IOException)
        assertEquals("INITIAL_HOP", downloadDnsStage(first))
        assertEquals("AFTER_REDIRECT", downloadDnsStage(redirected))
        assertEquals("UNDETERMINED", downloadDnsStage(raw))
        assertEquals("UnknownHostException", downloadFailureKind(redirected))
        val pending = DownloadFailureMessage.pending(redirected, DownloadFailureMessage.Phase.CONNECTION, 1, 0)
        assertTrue(pending.contains("redirecionamento"))
        assertFalse(pending.contains("unlisted.internal"))
    }
    @Test fun destinationFailureIsNotMisdiagnosedAsNetwork() {
        val text=DownloadFailureMessage.pending(IOException("storage"),
            DownloadFailureMessage.Phase.DESTINATION,1,0)
        assertTrue(text.contains("destino"))
        assertTrue(text.contains("pasta"))
    }
    @Test fun temporaryHttpErrorDoesNotClaimTheServerAskedForRetry() {
        val text = DownloadFailureMessage.pending(DownloadRetryableHttpFailure(500, null),
            DownloadFailureMessage.Phase.TRANSFER, 1, 10L)
        assertTrue(text.contains("HTTP 500"))
        assertFalse(text.contains("solicitou"))
    }
    @Test fun truncatedHttpBodyHasAnExplicitRetryDiagnostic() {
        val error = DownloadRanges.IncompleteBody(IOException("unexpected eof"))
        val text = DownloadFailureMessage.pending(
            error, DownloadFailureMessage.Phase.TRANSFER, 2, 16_850_000L,
        )
        assertEquals("IncompleteBody", downloadFailureKind(error))
        assertTrue(text.contains("encerrou a resposta"))
        assertTrue(text.contains("trechos já confirmados"))
        assertFalse(text.contains("Ainda não recebi dados"))
    }

    @Test fun timeoutAfterPartialDownloadStillAllowsRetry() {
        val text=DownloadFailureMessage.pending(SocketTimeoutException("timeout"),
            DownloadFailureMessage.Phase.TRANSFER,2,9_000_000)
        assertTrue(text.contains("servidor"))
        assertFalse(text.contains("Ainda não recebi dados"))
    }

    @Test fun derivedResourceDnsFailureKeepsItsStageAndMessage() {
        val raw = UnknownHostException("segment-cdn.internal")
        val derived = DownloadDnsLookupFailure(
            afterRedirect = false, cause = raw, derivedResource = true)
        assertEquals("DERIVED_RESOURCE", downloadDnsStage(derived))
        assertEquals("DERIVED_RESOURCE", downloadDnsStage(IOException("wrap", derived)))
        assertEquals("Recurso indicado pelo documento", downloadDnsStageLabel("DERIVED_RESOURCE"))
        val pending = DownloadFailureMessage.pending(
            derived, DownloadFailureMessage.Phase.CONNECTION, 1, 0)
        assertTrue(pending.contains("recurso indicado pelo documento"))
        assertTrue(pending.contains("DNS"))
        assertFalse(pending.contains("segment-cdn.internal"))
        // A redirect hop still wins over the derived-resource origin.
        val redirected = DownloadDnsLookupFailure(
            afterRedirect = true, cause = raw, derivedResource = true)
        assertEquals("AFTER_REDIRECT", downloadDnsStage(redirected))
    }

    @Test fun blockedDestinationIsNamedInsteadOfGenericConnectionFailure() {
        val blocked = DownloadDestinationBlockedFailure("Destino bloqueado")
        val pending = DownloadFailureMessage.pending(
            blocked, DownloadFailureMessage.Phase.CONNECTION, 1, 0)
        assertTrue(pending.contains("bloqueado por segurança"))
        assertTrue(pending.contains("VPN"))
        assertEquals("DownloadDestinationBlockedFailure", downloadFailureKind(blocked))
        assertEquals(null, downloadDnsStage(blocked))
    }

    @Test fun noProgressExhaustionOffersResumeAndLinkRenewal() {
        val dns = DownloadFailureMessage.noProgressExhausted(UnknownHostException("cdn"))
        assertTrue(dns.contains("DNS"))
        assertTrue(dns.contains("Retomar"))
        assertTrue(dns.contains("Atualizar link"))
        assertFalse(dns.contains("nova tentativa é automática"))
        val blocked = DownloadFailureMessage.noProgressExhausted(
            IOException("wrap", DownloadDestinationBlockedFailure("bloqueado")))
        assertTrue(blocked.contains("bloqueado por segurança"))
        assertTrue(blocked.contains("Retomar"))
        assertTrue(blocked.contains("Atualizar link"))
    }

    @Test fun genericTransferFailureShowsTheRealCause() {
        // The Ranma print: 0/146 partes, generic "interrompido" hid whether
        // the segment body was empty, invalid MPEG-TS or a redirect loop.
        val empty = DownloadFailureMessage.pending(
            IOException("O servidor respondeu sem entregar nenhum dado do segmento HLS (resposta vazia)"),
            DownloadFailureMessage.Phase.TRANSFER, 4, 0)
        assertTrue(empty.contains("resposta vazia"))
        assertTrue(empty.contains("Ainda não recebi dados"))
        val ts = DownloadFailureMessage.pending(
            IOException("Pacote MPEG-TS inválido ou erro de transporte"),
            DownloadFailureMessage.Phase.TRANSFER, 4, 0)
        assertTrue(ts.contains("MPEG-TS"))
    }

    @Test fun unknownCauseShowsClassOnlyWithoutLeakingHostOrUrl() {
        val text = DownloadFailureMessage.pending(
            IOException("unexpected end of stream on https://seg-cdn.internal/seg1.ts?token=secret"),
            DownloadFailureMessage.Phase.TRANSFER, 4, 0)
        assertTrue(text.contains("IOException"))
        assertFalse(text.contains("seg-cdn.internal"))
        assertFalse(text.contains("token"))
    }

    @Test fun genericNoProgressExhaustionNamesCauseAndActions() {
        val text = DownloadFailureMessage.noProgressExhausted(
            IOException("Redirecionamentos demais"))
        assertTrue(text.contains("Redirecionamentos demais"))
        assertTrue(text.contains("Retomar"))
        assertTrue(text.contains("Atualizar link"))
        assertFalse(text.contains("DNS"))
    }

    @Test fun segmentCauseComesFirstSoTheCardDoesNotTruncateIt() {
        val text = DownloadFailureMessage.pending(
            IOException("Segmento HLS 5/146 com conteúdo não reconhecido " +
                "(sem criptografia declarada)"),
            DownloadFailureMessage.Phase.TRANSFER, 1, 23_240_000)
        assertTrue(text.startsWith("Segmento HLS 5/146"))
        assertTrue(text.contains("nova tentativa"))
    }
}
