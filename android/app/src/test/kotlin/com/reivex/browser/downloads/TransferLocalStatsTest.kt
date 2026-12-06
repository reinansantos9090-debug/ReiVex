package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferLocalStatsTest {
    @Test fun countsOnlyInPeriodAndTreatsUnknownBytesAsZero() {
        val rows = listOf(
            TransferCatalogEntry(100, 99, true, DownloadCategory.VIDEO),
            TransferCatalogEntry(120, 12, true, DownloadCategory.DOCUMENT),
            TransferCatalogEntry(140, -5, false, DownloadCategory.VIDEO),
            TransferCatalogEntry(200, 56, true, DownloadCategory.VIDEO),
        )
        val stats = transferCatalogTotals(rows, 120, 150)
        assertEquals(2, stats.items)
        assertEquals(1, stats.complete)
        assertEquals(12L, stats.bytes)
        assertEquals(mapOf(DownloadCategory.DOCUMENT to 12L), stats.byCategory)
    }

    @Test fun saturatesWhenSummingLargeCatalogs() {
        val rows = listOf(
            TransferCatalogEntry(0, Long.MAX_VALUE, true, DownloadCategory.VIDEO),
            TransferCatalogEntry(5, 100, true, DownloadCategory.VIDEO),
        )
        val stats = transferCatalogTotals(rows, null, 10)
        assertEquals(2, stats.items)
        assertEquals(Long.MAX_VALUE, stats.bytes)
        assertEquals(mapOf(DownloadCategory.VIDEO to Long.MAX_VALUE), stats.byCategory)
    }
}
