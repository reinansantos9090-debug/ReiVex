package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserCaptureSourceEvidence.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BrowserCaptureSourceEvidenceTest {
    @Test fun mapsEverySupportedOptionOriginWithoutClaimingVerification() {
        val expected = mapOf(
            "download-link" to Source.PAGE_LINK,
            "visible-video" to Source.PAGE_OR_PLAYER_HINT,
            "source" to Source.PAGE_OR_PLAYER_HINT,
            "quality-link" to Source.PAGE_OR_PLAYER_HINT,
            "source-audio" to Source.PAGE_OR_PLAYER_HINT,
            "subtitle-track" to Source.PAGE_OR_PLAYER_HINT,
            "attachment" to Source.PAGE_REPORTED_RESPONSE,
            "response-media" to Source.PAGE_REPORTED_RESPONSE,
            "response-file" to Source.PAGE_REPORTED_RESPONSE,
            "range-media" to Source.PAGE_REPORTED_RESPONSE,
            "master" to Source.PLAYLIST_VARIANT,
        )
        for ((origin, source) in expected) {
            val evidence = BrowserCaptureSourceEvidence.fromCapture(origin, 41L)
            assertEquals(origin, source, evidence.source)
            if (source == Source.PLAYLIST_VARIANT) assertNull(origin, evidence.receivedAt)
            else assertEquals(origin, 41L, evidence.receivedAt)
        }
        assertEquals("Resposta informada pela página", Source.PAGE_REPORTED_RESPONSE.portugueseLabel)
    }

    @Test fun derivedPagedAndPlayerOnlyRecordsCannotInheritResponseOrTimestamp() {
        val paged = BrowserCaptureSourceEvidence.fromCapture(
            origin = null, receivedAt = 100L, validatedPagedLink = true,
        )
        val variant = BrowserCaptureSourceEvidence.fromCapture(
            origin = "response-media", receivedAt = 100L, derivedVariant = true,
        )
        val player = BrowserCaptureSourceEvidence.fromCapture(
            origin = "range-media", receivedAt = 100L, playerOnly = true,
        )
        assertEquals(Source.PAGE_LINK, paged.source)
        assertEquals(Source.PLAYLIST_VARIANT, variant.source)
        assertEquals(Source.PAGE_OR_PLAYER_HINT, player.source)
        listOf(paged, variant, player).forEach { assertNull(it.receivedAt) }
    }

    @Test fun ambiguousSyntheticRecordsAndUnrecognizedOriginsAreUnknown() {
        val ambiguous = listOf(
            BrowserCaptureSourceEvidence.fromCapture("download-link", 9L, true, true),
            BrowserCaptureSourceEvidence.fromCapture("response-media", 9L, true, playerOnly = true),
            BrowserCaptureSourceEvidence.fromCapture("master", 9L, derivedVariant = true, playerOnly = true),
        )
        val unknown = listOf(null, "", " ", "verified-response", " response-media", "source\n", "RESPONSE-MEDIA")
            .map { BrowserCaptureSourceEvidence.fromCapture(it, 9999L) }
        (ambiguous + unknown).forEach {
            assertEquals(Source.UNKNOWN, it.source)
            assertEquals("Origem não identificada", it.source.portugueseLabel)
            assertNull(it.receivedAt)
        }
    }

    @Test fun nativeReceiptIsNullableAndSignedRatherThanARequiredPositiveWallClockTime() {
        assertNull(BrowserCaptureSourceEvidence.fromCapture("response-media", null).receivedAt)
        val negative = BrowserCaptureSourceEvidence.fromCapture("response-media", -7L)
        val zero = BrowserCaptureSourceEvidence.fromCapture("source", 0L)
        assertEquals(-7L, negative.receivedAt)
        assertEquals(0L, zero.receivedAt)
        assertSame(zero, BrowserCaptureSourceEvidence.mostRecent(listOf(negative, zero)))
    }

    @Test fun selectsAnIntactObservationInsteadOfEscalatingItsSource() {
        val olderReport = BrowserCaptureSourceEvidence.fromCapture("attachment", 12L)
        val newerHint = BrowserCaptureSourceEvidence.fromCapture("quality-link", 20L)
        val timestampTie = BrowserCaptureSourceEvidence.fromCapture("response-file", 20L)
        val invalidLabel = BrowserCaptureSourceEvidence.fromCapture("verified", 100L)
        val evidence = BrowserCaptureSourceEvidence.mostRecent(
            listOf(olderReport, null, newerHint, timestampTie, invalidLabel),
        )
        assertSame(newerHint, evidence)
        assertEquals(Source.PAGE_OR_PLAYER_HINT, evidence?.source)
        assertEquals(20L, evidence?.receivedAt)
        assertEquals(Source.PAGE_REPORTED_RESPONSE, olderReport.source)
        assertEquals(12L, olderReport.receivedAt)
        assertEquals(Long.MAX_VALUE, BrowserCaptureSourceEvidence.mostRecent(
            listOf(
                BrowserCaptureSourceEvidence.fromCapture("source", Long.MIN_VALUE),
                BrowserCaptureSourceEvidence.fromCapture("source-audio", Long.MAX_VALUE),
            ),
        )?.receivedAt)
    }

    @Test fun fallsBackToFirstKnownUntimedObservationWithoutSourceRanking() {
        val unknown = BrowserCaptureSourceEvidence.fromCapture("invalid", 90L)
        val paged = BrowserCaptureSourceEvidence.fromCapture(null, null, validatedPagedLink = true)
        val report = BrowserCaptureSourceEvidence.fromCapture("response-media", null)
        assertSame(paged, BrowserCaptureSourceEvidence.mostRecent(listOf(unknown, paged, report)))
        assertSame(unknown, BrowserCaptureSourceEvidence.mostRecent(listOf(null, unknown)))
        assertNull(BrowserCaptureSourceEvidence.mostRecent(listOf(null)))
    }
}
