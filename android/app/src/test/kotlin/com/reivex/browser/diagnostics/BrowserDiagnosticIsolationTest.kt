package com.reivex.browser.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDiagnosticIsolationTest {
    private fun gates(mode: BrowserDiagnosticIsolation) = with(mode) {
        listOf(cosmeticScript, cosmeticListener, cosmeticReply, mediaScript, mediaListener)
    }

    @Test fun onlyTheSelectedBridgeOperationsAreSkipped() {
        val off = mapOf(1 to setOf(0, 1), 2 to setOf(2), 3 to setOf(0), 4 to setOf(1),
            5 to setOf(3, 4), 6 to setOf(3), 7 to setOf(4))
        BrowserDiagnosticIsolation.entries.forEach { mode ->
            val skipped = gates(mode).mapIndexedNotNull { index, enabled -> if (enabled) null else index }.toSet()
            assertEquals(mode.name, off[mode.code].orEmpty(), skipped)
        }
    }

    @Test fun exportedCodesAreUniqueAndStandardIsZero() {
        val codes = BrowserDiagnosticIsolation.entries.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        assertEquals(0, BrowserDiagnosticIsolation.STANDARD.code)
    }

    @Test fun aProbeIsConsumedExactlyOnceAndCanBeReplaced() {
        val trial = BrowserDiagnosticTrial()
        trial.arm(BrowserDiagnosticIsolation.VAULT_BRIDGE)
        trial.arm(BrowserDiagnosticIsolation.COSMETIC_BRIDGE)
        assertEquals(BrowserDiagnosticIsolation.COSMETIC_BRIDGE, trial.pending())
        assertEquals(BrowserDiagnosticIsolation.COSMETIC_BRIDGE, trial.claim(recording = true))
        assertEquals(BrowserDiagnosticIsolation.STANDARD, trial.claim(recording = true))
    }

    @Test fun anUnrecordedOrRestartedSessionUsesEveryBridge() {
        val trial = BrowserDiagnosticTrial()
        trial.arm(BrowserDiagnosticIsolation.COSMETIC_REPLY)
        assertTrue(gates(trial.claim(recording = false)).all { it })
        assertEquals(BrowserDiagnosticIsolation.STANDARD, trial.pending())
        assertEquals(BrowserDiagnosticIsolation.STANDARD, BrowserDiagnosticTrial().claim(recording = true))
    }
}
