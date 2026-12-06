package com.reivex.browser.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformStorageUsageTest {
    @Test fun androidDataIncludesCacheSoTotalDoesNotCountItTwice() {
        val usage = PlatformStorageUsage.fromSystem(app = 400, data = 280, cache = 100)
        assertEquals(680L, usage.total)
        assertEquals(400L, usage.app)
        assertEquals(180L, usage.dataWithoutCache)
        assertEquals(100L, usage.cache)
    }

    @Test fun handlesRacesAndBoundsWithoutOverflowsOrNegativeSizes() {
        val usage = PlatformStorageUsage.fromSystem(app = Long.MAX_VALUE, data = 50, cache = 80)
        assertEquals(Long.MAX_VALUE, usage.total)
        assertEquals(0L, usage.dataWithoutCache)
        assertEquals(80L, usage.cache)
        val invalid = PlatformStorageUsage.fromSystem(app = -1, data = -1, cache = -1)
        assertEquals(0L, invalid.total)
        assertEquals(0L, invalid.cache)
    }
}
