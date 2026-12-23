package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadCardControlsTest {
    @Test
    fun `primary action keeps the existing download commands for each state`() {
        assertEquals(DownloadCardAction.OPEN, downloadCardAction("COMPLETE"))
        (DownloadState.pending - "SAVING").forEach { state ->
            assertEquals(DownloadCardAction.PAUSE, downloadCardAction(state))
        }
        assertEquals(DownloadCardAction.RESUME, downloadCardAction("PAUSED"))
        assertEquals(DownloadCardAction.RESUME, downloadCardAction("ERROR"))
        assertEquals(DownloadCardAction.RESTART, downloadCardAction("CORRUPT"))
        assertNull(downloadCardAction("CANCELLED"))
        assertNull(downloadCardAction("SAVING"))
        assertNull(downloadCardAction("UNKNOWN"))
    }

    @Test
    fun `only confirmed link failures ask for a new link`() {
        for (status in listOf(401,403,404,410)) {
            assertEquals(DownloadCardAction.RENEW_LINK, downloadCardAction("ERROR", status))
            assertEquals(DownloadCardAction.RESUME, downloadCardAction("PAUSED", status))
        }
        for (status in listOf(-1,200,408,429,500,503)) {
            assertEquals(DownloadCardAction.RESUME, downloadCardAction("ERROR", status))
        }
    }

    @Test
    fun `server deadline cannot be cleared by a manual retry`() {
        assertEquals(9_000L, protectedDownloadRetryUntil("WAITING", 9_000, 429))
        assertEquals(9_000L, protectedDownloadRetryUntil("ERROR", 9_000, 503))
        assertEquals(10_000L, protectedDownloadRetryUntil("ERROR", 11_000, 500, 10_000))
        assertEquals(0L, protectedDownloadRetryUntil("ERROR", 9_000, 404))
    }

    @Test
    fun `active transfer with measured data draws a determinate bar`() {
        assertEquals(DownloadCardProgress.Fraction(0f), downloadCardProgress("DOWNLOADING", 0))
        assertEquals(DownloadCardProgress.Fraction(0.42f), downloadCardProgress("DOWNLOADING", 42))
        assertEquals(DownloadCardProgress.Fraction(0.92f), downloadCardProgress("PAUSED", 92))
    }

    @Test
    fun `unknown transfer length is indeterminate only while processing`() {
        assertEquals(DownloadCardProgress.Indeterminate, downloadCardProgress("DOWNLOADING", null))
        assertEquals(DownloadCardProgress.Indeterminate, downloadCardProgress("DOWNLOADING", 100))
        assertEquals(DownloadCardProgress.Indeterminate, downloadCardProgress("VERIFYING", null))
        assertEquals(DownloadCardProgress.Indeterminate, downloadCardProgress("SAVING", 100))
        assertEquals(DownloadCardProgress.Hidden, downloadCardProgress("PAUSED", null))
        assertEquals(DownloadCardProgress.Hidden, downloadCardProgress("WAITING", 45))
        assertEquals(DownloadCardProgress.Hidden, downloadCardProgress("COMPLETE", 100))
    }

    @Test
    fun `eta label never promises time without a known total`() {
        assertEquals("Tempo restante: \u2248 02:00",
            downloadEtaLabel("DOWNLOADING", "02:00", hasKnownTotal = true, showEta = true))
        assertEquals("Tempo restante: indispon\u00edvel (tamanho total desconhecido)",
            downloadEtaLabel("DOWNLOADING", null, hasKnownTotal = false, showEta = true))
        assertNull(downloadEtaLabel("DOWNLOADING", null, hasKnownTotal = true, showEta = true))
        assertNull(downloadEtaLabel("PAUSED", null, hasKnownTotal = false, showEta = true))
        assertNull(downloadEtaLabel("COMPLETE", null, hasKnownTotal = false, showEta = true))
        assertNull(downloadEtaLabel("DOWNLOADING", "02:00", hasKnownTotal = true, showEta = false))
    }
}
