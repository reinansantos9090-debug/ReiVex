package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserDiscoveryBadgeTest {
    @Test fun noCountIsShownUntilOptionsAreFound() {
        assertNull(BrowserDiscoveryBadge.text(0))
        assertNull(BrowserDiscoveryBadge.text(-1))
        assertEquals("Encontrar opções de download na página", BrowserDiscoveryBadge.description(false, 0))
    }

    @Test fun countAndAccessibleDescriptionFollowDetectedOptions() {
        assertEquals("1", BrowserDiscoveryBadge.text(1))
        assertEquals("Revisar 1 opção de download encontrada", BrowserDiscoveryBadge.description(false, 1))
        assertEquals("3", BrowserDiscoveryBadge.text(3))
        assertEquals("Revisar 3 opções de download encontradas", BrowserDiscoveryBadge.description(false, 3))
    }

    @Test fun visualCountIsCappedButAccessibleCountIsExact() {
        assertEquals("99+", BrowserDiscoveryBadge.text(100))
        assertEquals("Revisar 100 opções de download encontradas", BrowserDiscoveryBadge.description(false, 100))
    }

    @Test fun homeActionKeepsItsDownloadsLabelAndNoBadge() {
        assertNull(BrowserDiscoveryBadge.text(0))
        assertEquals("Downloads", BrowserDiscoveryBadge.description(true, 20))
    }
}
