package com.reivex.browser.diagnostics

import org.junit.Assert.*
import org.junit.Test

class BrowserDiagnosticIsolationTest {
    private fun gates(s: BrowserDiagnosticSelection) = with(s) {
        listOf(cosmeticScript, cosmeticListener, cosmeticReply, mediaScript, mediaListener, nativeAdBlock, mediaCallbacks)
    }

    @Test fun standardAndAllControlEveryGate() {
        assertTrue(gates(BrowserDiagnosticSelection.STANDARD).all { it })
        assertTrue(gates(BrowserDiagnosticSelection.ALL).none { it })
        assertFalse(BrowserDiagnosticIsolation.STANDARD in BrowserDiagnosticSelection.ALL)
        assertEquals(BrowserDiagnosticSelection.ALL, BrowserDiagnosticSelection.fromMask(-1))
    }

    @Test fun individualAndPairedGatesAreIndependent() {
        val expected = mapOf(1 to setOf(0, 1), 2 to setOf(2), 3 to setOf(0), 4 to setOf(1),
            5 to setOf(3, 4), 6 to setOf(3), 7 to setOf(4), 16 to setOf(5), 17 to setOf(6))
        for (part in BrowserDiagnosticIsolation.entries) {
            val actual = gates(BrowserDiagnosticSelection.STANDARD.with(part, true))
                .mapIndexedNotNull { i, enabled -> i.takeUnless { enabled } }.toSet()
            assertEquals(part.name, expected[part.code].orEmpty(), actual)
        }
    }

    @Test fun disablingAParentDoesNotOverwriteAChildExclusion() {
        val stored = BrowserDiagnosticSelection.STANDARD
            .with(BrowserDiagnosticIsolation.COSMETIC_BRIDGE, true)
            .with(BrowserDiagnosticIsolation.COSMETIC_SCRIPT, true)
        val readBack = BrowserDiagnosticSelection.fromMask(stored.mask or (1 shl 30))
        assertEquals(stored, readBack)
        val next = readBack.with(BrowserDiagnosticIsolation.COSMETIC_BRIDGE, false)
        assertFalse(next.cosmeticScript)
        assertTrue(next.cosmeticListener)
    }

    @Test fun everyComponentHasOneStableDistinctBit() {
        val bits = BrowserDiagnosticIsolation.entries.filterNot { it == BrowserDiagnosticIsolation.STANDARD }.map { it.bit }
        assertTrue(bits.all { Integer.bitCount(it) == 1 })
        assertEquals(bits.size, bits.toSet().size)
    }
}
