package com.reivex.browser.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickSettingsTilePolicyTest {
    @Test
    fun eachSlotHasUsefulDistinctDefaultDestination() {
        assertEquals(listOf("downloads", "browser", "torrents", "home"), (0..3).map(QuickSettingsTilePolicy::defaultActionFor))
    }

    @Test
    fun eachSlotAcceptsOnlyKnownInternalDestinations() {
        for (slot in 0..3) {
            assertEquals("browser", QuickSettingsTilePolicy.sanitize(slot, "browser"))
            assertEquals(QuickSettingsTilePolicy.defaultActionFor(slot), QuickSettingsTilePolicy.sanitize(slot, "https://example.com"))
            assertEquals(QuickSettingsTilePolicy.defaultActionFor(slot), QuickSettingsTilePolicy.sanitize(slot, "external.activity"))
        }
    }
}
