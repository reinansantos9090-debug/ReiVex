package com.reivex.browser.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteDataCleanupTest {
    @Test fun normalizesDomainsAndHttpUrlsToHostScope() {
        assertEquals("example.com", normalizeSiteForDeletion("  EXAMPLE.COM. "))
        assertEquals("www.example.com", normalizeSiteForDeletion("https://www.example.com/path?q=1"))
        assertEquals("xn--bcher-kva.example", normalizeSiteForDeletion("bücher.example"))
    }

    @Test fun rejectsUnsafeOrUnparseableSiteInputs() {
        assertNull(normalizeSiteForDeletion(""))
        assertNull(normalizeSiteForDeletion("javascript:alert(1)"))
        assertNull(normalizeSiteForDeletion("https://user:pass@example.com"))
        assertNull(normalizeSiteForDeletion("https://"))
        assertNull(normalizeSiteForDeletion("localhost"))
    }

    @Test fun confirmationNamesTheExactHostAndProfileAndExplainsScope() {
        val confirmation = siteDeletionConfirmation("www.example.com", "Trabalho")
        assertTrue(confirmation.contains("www.example.com"))
        assertTrue(confirmation.contains("Trabalho"))
        assertTrue(confirmation.contains("subdomínios"))
        assertTrue(confirmation.contains("conteúdo incorporado"))
    }
}
