package com.reivex.browser.settings

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessExitDiagnosticsTest {
    @Test fun onlyDecodesExactAppDefinedProcessContext() {
        assertEquals("Tela Downloads em uso", sanitizedDownloadsProcessContext(downloadsProcessMarker(true)))
        assertEquals("Tela Downloads não estava ativa", sanitizedDownloadsProcessContext(downloadsProcessMarker(false)))
        assertNull(sanitizedDownloadsProcessContext(null))
        assertNull(sanitizedDownloadsProcessContext("RVX-D1:open:private.example".toByteArray()))
        assertNull(sanitizedDownloadsProcessContext(ByteArray(128) { 42 }))
    }

    @Test fun reportContainsCategoriesAndOptionalNumbersNotRawState() {
        val report = renderProcessExitReport(36, "1.2", 4, listOf(
            SafeProcessExitRecord(ApplicationExitInfo.REASON_CRASH_NATIVE, 6, 25_600L,
                "RVX-D1:open:contains-private-text".toByteArray()),
            SafeProcessExitRecord(ApplicationExitInfo.REASON_LOW_MEMORY, 0, 0L, downloadsProcessMarker(false)),
        ))
        assertTrue(report.contains("Falha nativa (código Android"))
        assertTrue(report.contains("Status: 6"))
        assertTrue(report.contains("PSS: 25600 KiB"))
        assertTrue(report.contains("Memória insuficiente"))
        assertTrue(report.contains("Tela Downloads não estava ativa"))
        assertTrue(report.contains("Android 36"))
        assertFalse(report.contains("contains-private-text"))
        assertFalse(report.contains("PSS: 0"))
    }
}
