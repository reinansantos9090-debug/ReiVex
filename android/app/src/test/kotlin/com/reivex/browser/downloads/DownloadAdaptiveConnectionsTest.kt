package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadAdaptiveConnectionsTest {
    @Test fun overloadReducesLaterAttemptsInBoundedSteps() {
        assertEquals(16, adaptiveConnectionsAfterOverload(32, 0, true, 0, 429))
        assertEquals(8, adaptiveConnectionsAfterOverload(32, 16, true, 0, 503))
        assertEquals(1, adaptiveConnectionsAfterOverload(2, 0, true, 0, 503))
        assertNull(adaptiveConnectionsAfterOverload(32, 1, true, 0, 429))
        assertEquals(8, effectiveAdaptiveConnections(32, 8, true, 0))
        assertEquals(4, effectiveAdaptiveConnections(4, 8, true, 0))
    }

    @Test fun userOverridesUnknownStatusAndCompatibilityAreNotChanged() {
        assertNull(adaptiveConnectionsAfterOverload(16, 0, true, 16, 429))
        assertNull(adaptiveConnectionsAfterOverload(16, 0, false, 0, 429))
        assertNull(adaptiveConnectionsAfterOverload(16, 0, true, 0, 403))
        assertNull(adaptiveConnectionsAfterOverload(16, 0, true, 0, 500))
        assertEquals(8, effectiveAdaptiveConnections(8, 1, true, 8))
        assertEquals(8, effectiveAdaptiveConnections(8, 1, false, 0))
        assertEquals(8, effectiveAdaptiveConnections(8, 33, true, 0))
    }
}
