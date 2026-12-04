package com.reivex.browser.medialibrary.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkPolicyTest {
    @Test fun acceptsRecognizedLicensesThatAllowCommercialReuse() {
        assertEquals("CC0 1.0", artworkLicense("cc0"))
        assertEquals("CC BY-SA 4.0", artworkLicense("CC  BY-SA 4.0"))
        assertEquals("Domínio público", artworkLicense("Public domain"))
    }

    @Test fun refusesUnknownOrCommerciallyRestrictedLicenses() {
        for (label in listOf("", "Public domain outside the USA", "CC BY-NC 4.0", "Fair use", "CC BY-ND 3.0", "GFDL")) {
            assertNull(label, artworkLicense(label))
        }
    }

    @Test fun normalizesTitleWithoutChangingWordOrder() {
        assertEquals("o castelo animado", normalizedCatalogTitle("  O Castélo – Animado "))
    }
}
