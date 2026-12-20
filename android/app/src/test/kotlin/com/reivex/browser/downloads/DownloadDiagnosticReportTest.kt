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

    @Test fun dnsStageIsReportedWithoutRevealingTheDestination() {
        val report = DownloadDiagnosticReport.render(JSONObject()
            .put("lastFailureKind", "UnknownHostException").put(DOWNLOAD_LAST_DNS_STAGE, "AFTER_REDIRECT")
            .put("sourceHost", "internal.test").put("effectiveHost", "restricted.test"))
        assertTrue(report.contains("Após redirecionamento"))
        assertFalse(report.contains("internal.test"))
        assertFalse(report.contains("restricted.test"))
    }

    @Test fun labelsTruncatedHttpResponsesSeparatelyFromGenericIoFailures() {
        val report = DownloadDiagnosticReport.render(JSONObject()
            .put("state", "WAITING")
            .put("lastFailurePhase", "TRANSFER")
            .put("lastFailureKind", "IncompleteBody")
            .put("bytes", 16_850_000L)
            .put("attempts", 2))
        assertTrue(report.contains("Resposta HTTP incompleta"))
        assertTrue(report.contains("Bytes confirmados: 16850000"))
    }

    @Test fun unknownOrMalformedInputsAreNotRepublished() {
        val hostile = "GET https://privado.example/?token=123"
        val row = JSONObject().put(DOWNLOAD_LAST_DNS_STAGE, hostile).put("state", hostile).put("lastFailurePhase", hostile)
            .put("lastFailureKind", hostile).put("lastHttpStatus", 700).put("attempts", -5)
            .put("bytes", 50).put("total", 25)
        val report = DownloadDiagnosticReport.render(row)
        assertFalse(report.contains(hostile))
        assertTrue(report.contains("Último HTTP confirmado: Não informado"))
        assertTrue(report.contains("Total conhecido: Não informado"))
    }

    @Test fun distinguishesPreviewSizeFromFinalResponseAndConfirmedWrites() {
        val report = DownloadDiagnosticReport.render(JSONObject()
            .put("detectedSize", 900L).put("detectedSizeExact", true)
            .put("bytes", 0L).put("total", -1L)
            .put(EXTERNAL_TRANSFER_TRACE, JSONObject()
                .put("stage", "RESPONSE").put("request", "GET").put("transport", "PLATFORM")
                .put("status", 206).put("redirects", 2).put("responseHeaders", 14)
                .put("privateHeader", "DO-NOT-LOG")))
        assertTrue(report.contains("Tamanho detectado antes de baixar: 900 bytes (informado)"))
        assertTrue(report.contains("Bytes confirmados: 0"))
        assertTrue(report.contains("Forma da requisição: GET sem Range"))
        assertTrue(report.contains("Resposta final desta tentativa: 206"))
        assertTrue(report.contains("Redirecionamentos seguidos: 2"))
        assertTrue(report.contains("Content-Length, Content-Range, Content-Disposition"))
        assertFalse(report.contains("Content-Type"))
        assertFalse(report.contains("DO-NOT-LOG"))
    }

    @Test fun partialDiagnosticsDoNotReuseAResponseFromPreviousAttempt() {
        val trace = DownloadExternalTransferTrace()
        trace.opening(whole = true, range = false, okHttp = true, proxied = false)
        trace.redirected()
        val row = JSONObject().put("lastHttpStatus", -1)
        trace.save(row)
        val report = DownloadDiagnosticReport.render(row)
        assertTrue(report.contains("Abrindo a conexão, sem resposta final"))
        assertTrue(report.contains("Resposta final desta tentativa: Não informado"))
        assertTrue(report.contains("Redirecionamentos seguidos: 1"))
        assertFalse(report.contains("Gravação sincronizada"))
    }

    @Test fun distinguishesReadWriteAndSyncWithoutPersistingHeaderValues() {
        val connection = object : java.net.HttpURLConnection(java.net.URL("https://private.invalid/path?signed=hidden")) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getHeaderField(name: String?) =
                "private-filename.mp4".takeIf { name == "Content-Disposition" }
        }
        val trace = DownloadExternalTransferTrace()
        val row = JSONObject()
        fun report() = DownloadDiagnosticReport.render(row.also(trace::save))
        trace.opening(whole = true, range = false, okHttp = true, proxied = true)
        trace.received(200, connection)
        trace.bodyRead()
        assertTrue(report().contains("Primeiros bytes lidos"))
        trace.bodyWritten()
        assertTrue(report().contains("Primeiros bytes gravados, sem confirmação de sincronização"))
        trace.bodySynced()
        val synced = report()
        assertTrue(synced.contains("Gravação sincronizada"))
        assertTrue(synced.contains("Proxy configurado"))
        assertTrue(synced.contains("Content-Disposition"))
        assertFalse(synced.contains("private"))
        assertFalse(row.toString().contains("private"))
        assertFalse(row.toString().contains("signed"))
    }

    @Test fun derivedDnsStageAndBlockedDestinationAreClassified() {
        val derived = DownloadDiagnosticReport.render(JSONObject()
            .put("state", "ERROR").put("lastFailureKind", "UnknownHostException")
            .put(DOWNLOAD_LAST_DNS_STAGE, "DERIVED_RESOURCE").put("bytes", 0L))
        assertTrue(derived.contains("Recurso indicado pelo documento"))
        val blocked = DownloadDiagnosticReport.render(JSONObject()
            .put("state", "ERROR")
            .put("lastFailureKind", "DownloadDestinationBlockedFailure")
            .put("bytes", 0L))
        assertTrue(blocked.contains("Destino bloqueado por segurança"))
        assertFalse(blocked.contains("Não classificada"))
    }
}
