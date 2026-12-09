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
}
