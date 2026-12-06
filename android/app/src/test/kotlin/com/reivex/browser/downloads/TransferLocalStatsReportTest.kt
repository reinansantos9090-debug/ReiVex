package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferLocalStatsReportTest {
    @Test fun exportsOnlyTheSelectedAggregatePeriodsAndFixedCategories() {
        val catalog = TransferCatalogTotals(4, 1, 420, mapOf(DownloadCategory.VIDEO to 400, DownloadCategory.OTHER to 20))
        val body = DownloadBodyByteTotals(76, 18765, 26544)
        val report = renderTransferLocalStatsReport(catalog, 7, body, 1)
        assertTrue(report.contains("HTTP — hoje (UTC)"))
        assertTrue(report.contains("Bytes de corpo registrados: 76"))
        assertTrue(report.contains("Catálogo (últimos 7 dias, por data de inclusão)"))
        assertTrue(report.contains("Vídeos: 400 bytes"))
        assertFalse(report.contains("18765"))
        assertFalse(report.contains("26544"))
    }

    @Test fun distinguishesMissingMeasurementsFromMeasuredZero() {
        val empty = renderTransferLocalStatsReport(null, 0, DownloadBodyByteTotals(0, 0, 0), 30)
        assertTrue(empty.contains("Bytes de corpo registrados: 0"))
        assertTrue(empty.contains("Catálogo (todos os registros, por data de inclusão)\nDados indisponíveis."))
        val catalogOnly = renderTransferLocalStatsReport(TransferCatalogTotals(0, 0, 0, emptyMap()), 30, null, 7)
        assertTrue(catalogOnly.contains("HTTP — últimos 7 dias (UTC)\nDados indisponíveis."))
        assertTrue(catalogOnly.contains("Registros: 0"))
        assertThrows(IllegalArgumentException::class.java) { renderTransferLocalStatsReport(null, 3, null, 60) }
    }
}
