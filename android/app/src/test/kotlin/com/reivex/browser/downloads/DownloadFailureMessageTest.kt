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
    @Test fun timeoutAfterPartialDownloadStillAllowsRetry() {
        val text=DownloadFailureMessage.pending(SocketTimeoutException("timeout"),
            DownloadFailureMessage.Phase.TRANSFER,2,9_000_000)
        assertTrue(text.contains("servidor"))
        assertFalse(text.contains("Ainda não recebi dados"))
    }
}
