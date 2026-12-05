package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserAddressBarPlacementTest {
    @Test fun defaultsToTopAndAcceptsOnlyKnownStoredValues() {
        assertEquals(BrowserAddressBarPlacement.TOP, BrowserAddressBarPlacement.fromPreference(null))
        assertEquals(BrowserAddressBarPlacement.TOP, BrowserAddressBarPlacement.fromPreference("unknown"))
        assertEquals(BrowserAddressBarPlacement.TOP, BrowserAddressBarPlacement.fromPreference("top"))
        assertEquals(BrowserAddressBarPlacement.BOTTOM, BrowserAddressBarPlacement.fromPreference("bottom"))
    }
}
