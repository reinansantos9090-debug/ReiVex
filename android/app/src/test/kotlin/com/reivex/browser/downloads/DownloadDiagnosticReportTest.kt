package com.reivex.browser.downloads

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadDiagnosticReportTest {
    @Test fun reportContainsOnlyAllowlistedCategoriesAndNumericObservations() {
        val row = JSONObject().put("state", "WAITING").put("lastFailurePhase", "TRANSFER")
            .put("lastFailureKind", "SocketTimeoutException").put("lastHttpStatus", 503)
            .put("bytes", 5).put("total", 25).put("attempts", 2)
        val expected = DownloadDiagnosticReport.render(row)
        for (key in listOf("name", "url", "sourceHost", "effectiveHost", "requestHeaderNames", "secret",
            "message", "transferUri", "destination", "cookie", "authorization", "id")) {
            row.put(key, "SEGREDO-$key")
        }
        assertEquals(expected, DownloadDiagnosticReport.render(row))
        assertTrue(expected.contains("503"))
        assertTrue(expected.contains("Tempo limite da conexão"))
        assertTrue(expected.contains("Bytes confirmados: 5"))
    }

    @Test fun unknownOrMalformedInputsAreNotRepublished() {
        val hostile = "GET https://privado.example/?token=123"
        val row = JSONObject().put("state", hostile).put("lastFailurePhase", hostile)
            .put("lastFailureKind", hostile).put("lastHttpStatus", 700).put("attempts", -5)
            .put("bytes", 50).put("total", 25)
        val report = DownloadDiagnosticReport.render(row)
        assertFalse(report.contains(hostile))
        assertTrue(report.contains("Último HTTP confirmado: Não informado"))
        assertTrue(report.contains("Total conhecido: Não informado"))
    }

    @Test fun historyExportsOrderedCategoriesWithoutTimesAmountsOrIdentifiers() {
        val first = DownloadRetryHistoryPolicy.Event(
            1754321567999L, DownloadFailureMessage.Phase.CONNECTION,
            DownloadRetryHistoryPolicy.Failure.HTTP_STATUS, 503, 1754321571000L, 938573L,
        )
        val second = DownloadRetryHistoryPolicy.Event(
            1754321578000L, DownloadFailureMessage.Phase.TRANSFER,
            DownloadRetryHistoryPolicy.Failure.EARLY_EOF,
        )
        val initial = DownloadRetryHistoryPolicy.append(null, 789123L, first)
        val history = checkNotNull(DownloadRetryHistoryPolicy.append(initial, 789123L, second))
        val row = JSONObject().put("generation", 789123L).put(DOWNLOAD_RETRY_HISTORY, history)
        val report = DownloadDiagnosticReport.render(row)
        val lines = report.lineSequence().filter { it.startsWith("- ") }.toList()
        assertEquals(listOf(
            "- Conexão · Resposta HTTP · HTTP 503 · retentativa automática programada",
            "- Transferência · Transferência interrompida",
        ), lines)
        for (secret in listOf("789123", "1754321567999", "1754321571000", "1754321578000", "938573", history)) {
            assertFalse(report.contains(secret))
        }
    }

    @Test fun malformedRowsAndOtherGenerationsDoNotLeakIntoReport() {
        val event = DownloadRetryHistoryPolicy.Event(
            107L, DownloadFailureMessage.Phase.CONNECTION, DownloadRetryHistoryPolicy.Failure.DNS,
        )
        val history = checkNotNull(DownloadRetryHistoryPolicy.append(null, 2L, event))
        val privatePayload = "https://privado.example/?token=SEGREDO"
        val row = JSONObject().put("generation", 2L)
        assertTrue(DownloadDiagnosticReport.render(row.put(DOWNLOAD_RETRY_HISTORY, history + "\n$privatePayload"))
            .contains("- Conexão · Servidor não localizado"))
        assertFalse(DownloadDiagnosticReport.render(row).contains(privatePayload))
        for (invalidGeneration in listOf(3, 2.3, "2", JSONObject.NULL)) {
            assertTrue(DownloadDiagnosticReport.render(row.put("generation", invalidGeneration))
                .contains("Falhas recentes nesta transferência: sem registros."))
        }
    }
}
