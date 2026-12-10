package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadAdaptiveMobileSizeTest {
    @Test fun verifiedSpansSumAndUnknownOrOverflowCannotBecomeAnEstimate() {
        assertEquals(750L, knownAdaptivePayloadBytes(sequenceOf(50L, 200L, 500L)))
        assertNull(knownAdaptivePayloadBytes(sequenceOf(50L, null, 100L)))
        assertNull(knownAdaptivePayloadBytes(sequenceOf(Long.MAX_VALUE, 1L)))
        assertNull(knownAdaptivePayloadBytes(sequenceOf(0L)))
        assertNull(knownAdaptivePayloadBytes(emptySequence()))
    }

    @Test fun extraChunkedPayloadCannotReadPastOneByteOverTheDeclaredRange() {
        val raw = java.io.ByteArrayInputStream(ByteArray(1_024))
        val bounded = BoundedAdaptiveWireBody(raw, 100L)
        assertThrows(java.io.IOException::class.java) { bounded.read(ByteArray(512), 0, 512) }
        assertEquals(101L, bounded.received)
        assertEquals(923, raw.available())
        val exact = BoundedAdaptiveWireBody(java.io.ByteArrayInputStream(ByteArray(100)), 100L)
        assertEquals(100, exact.read(ByteArray(512), 0, 512))
        assertEquals(-1, exact.read())
    }

    @Test fun networkChangeBlocksUnconfirmedPartsWhileAdmissibleKnownPayloadKeepsGoing() {
        var restricted = false
        var now = 1L
        val guard = MobileFileSizeGuard(100L, { now }, { restricted })
        guard.check(null, immediately = true)
        restricted = true
        now += 300
        assertThrows(MobileFileSizeDeferred::class.java) { guard.check(null) }
        guard.check(100L)
        val error = assertThrows(MobileFileSizeDeferred::class.java) { guard.check(101L) }
        assertEquals(101L, error.verifiedSize)
    }
}
