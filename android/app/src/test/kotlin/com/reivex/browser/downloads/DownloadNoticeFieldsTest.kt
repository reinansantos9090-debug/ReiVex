package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadNoticeFieldsTest {
    @Test fun onlyAllowedFieldsAppearWithoutFabricatingMissingMeasurements() {
        val selected = setOf(DownloadNoticeField.AVERAGE_RATE, DownloadNoticeField.RECEIVED, DownloadNoticeField.ELAPSED)
        assertEquals("Baixando • 4 MB recebidos • Média: 8 kB/s",
            downloadNoticeDetail(selected, "Baixando", 21, "4 MB", "20 MB", "20 kB/s", "8 kB/s", null, "10 s"))
        assertEquals("Baixando", downloadNoticeDetail(emptySet(), "Baixando", 100, "4 MB", "20 MB", null, null, null, null))
        assertEquals("Baixando • Total: 20 MB",
            downloadNoticeDetail(setOf(DownloadNoticeField.TOTAL), "Baixando", 21, "4 MB", "20 MB", null, null, null, null))
    }

    @Test fun supportedStoredValuesAndExplicitlyEmptySurviveRestore() {
        val defaults = DownloadNoticeField.defaults
        assertEquals(defaults, DownloadNoticeField.fromStored(null))
        assertEquals(defaults, DownloadNoticeField.fromStored(setOf("obsolete")))
        assertEquals(emptySet<DownloadNoticeField>(), DownloadNoticeField.fromStored(emptySet()))
        assertEquals(setOf(DownloadNoticeField.CANCEL), DownloadNoticeField.fromStored(setOf("CANCEL", "obsolete")))
    }
}
