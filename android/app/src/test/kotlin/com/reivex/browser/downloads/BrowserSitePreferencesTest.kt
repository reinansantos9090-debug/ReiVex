package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSitePreferencesTest {
    @Test fun imagePreferenceUsesExactSecureOriginAndDefaultsOnRedirectOrigins() {
        val disabled = BrowserSitePreferences.setImagesDisabled(emptySet(), "https://example.org/a", true)
        assertTrue(BrowserSitePreferences.imagesDisabled(disabled, "https://example.org/b"))
        assertFalse(BrowserSitePreferences.imagesDisabled(disabled, "https://www.example.org/"))
        assertFalse(BrowserSitePreferences.imagesDisabled(disabled, "https://example.org:8443/"))
        assertFalse(BrowserSitePreferences.imagesDisabled(disabled, "http://example.org/"))
        assertFalse(BrowserSitePreferences.imagesDisabled(disabled, "https://redirected.example/"))
        assertTrue(BrowserSitePreferences.setImagesDisabled(disabled, "https://example.org", false).isEmpty())
    }

    @Test fun imagePreferenceRejectsInvalidOriginsAndBoundsCanonicalEntries() {
        for (url in listOf("http://example.org", "file:///tmp/x", "https://user@example.org")) {
            assertEquals(emptySet<String>(), BrowserSitePreferences.setImagesDisabled(emptySet(), url, true))
        }
        val full = (1..BrowserSitePreferences.MAX_SITES).map { "https://img$it.example" }.toSet()
        assertEquals(BrowserSitePreferences.MAX_SITES,
            BrowserSitePreferences.setImagesDisabled(full, "https://extra.example", true).size)
        assertEquals(full, BrowserSitePreferences.canonicalizeImageOrigins(full + "bad"))
    }
    @Test fun siteModesMatchOnlyAnExactHttpsOrigin() {
        val stored = BrowserSitePreferences.set(
            emptySet(), "https://Example.org:443/watch?id=1", BrowserSiteDisplayMode.DESKTOP,
        )

        assertEquals(setOf("https://example.org|D"), stored)
        assertEquals(BrowserSiteDisplayMode.DESKTOP,
            BrowserSitePreferences.forOrigin(stored, "https://example.org/another/path"))
        assertEquals(BrowserSiteDisplayMode.PROFILE_DEFAULT,
            BrowserSitePreferences.forOrigin(stored, "https://www.example.org/watch"))
        assertEquals(BrowserSiteDisplayMode.PROFILE_DEFAULT,
            BrowserSitePreferences.forOrigin(stored, "https://example.org:8443/watch"))
        assertEquals(BrowserSiteDisplayMode.PROFILE_DEFAULT,
            BrowserSitePreferences.forOrigin(stored, "http://example.org/watch"))
    }

    @Test fun profileDefaultIsTheOnlyInheritedModeAndExplicitChoicesResolveAsExpected() {
        assertTrue(BrowserSitePreferences.resolve(BrowserSiteDisplayMode.PROFILE_DEFAULT, true))
        assertFalse(BrowserSitePreferences.resolve(BrowserSiteDisplayMode.PROFILE_DEFAULT, false))
        assertFalse(BrowserSitePreferences.resolve(BrowserSiteDisplayMode.MOBILE, true))
        assertTrue(BrowserSitePreferences.resolve(BrowserSiteDisplayMode.DESKTOP, false))

        val unset = BrowserSitePreferences.set(
            setOf("https://example.org|M"), "https://example.org/page", BrowserSiteDisplayMode.PROFILE_DEFAULT,
        )
        assertTrue(unset.isEmpty())
        assertEquals(BrowserSiteDisplayMode.PROFILE_DEFAULT,
            BrowserSitePreferences.forOrigin(unset, "https://example.org"))
    }

    @Test fun invalidOriginsCannotCreateSiteRules() {
        val initial = setOf("https://example.org|M")
        listOf("http://example.org", "https://user:secret@example.org", "file:///tmp/page.html")
            .forEach { invalid ->
                assertEquals(initial,
                    BrowserSitePreferences.set(initial, invalid, BrowserSiteDisplayMode.DESKTOP))
            }
    }

    @Test fun codecDropsMalformedEntriesAndCapsSiteRules() {
        val malformed = setOf(
            "https://EXAMPLE.org|D", "https://example.org/path|D", "http://example.org|D",
            "https://user:secret@example.org|M", "https://valid.example|M", "https://bad.example|other", "bad",
        )
        assertEquals(setOf("https://valid.example|M"), BrowserSitePreferences.canonicalize(malformed))

        val full = (1..BrowserSitePreferences.MAX_SITES).map { "https://site$it.example|D" }.toSet()
        assertEquals(full, BrowserSitePreferences.set(full, "https://extra.example", BrowserSiteDisplayMode.MOBILE))
        val removed = BrowserSitePreferences.set(full, "https://site1.example", BrowserSiteDisplayMode.PROFILE_DEFAULT)
        assertEquals(BrowserSitePreferences.MAX_SITES - 1, removed.size)
        assertFalse(removed.any { it.startsWith("https://site1.example|") })
    }

    @Test fun tabOverrideWinsAndCanBeResetToFollowTheSiteOrProfile() {
        val site = BrowserSitePreferences.forOrigin(
            BrowserSitePreferences.set(emptySet(), "https://example.org", BrowserSiteDisplayMode.DESKTOP),
            "https://example.org/page",
        )
        assertTrue(BrowserSitePreferences.resolve(site, false))
        assertFalse(BrowserSitePreferences.resolve(site, false, tabOverride = false))
        assertTrue(BrowserSitePreferences.resolve(site, false, tabOverride = true))
        assertTrue(BrowserSitePreferences.resolve(site, false, tabOverride = null))
    }
}
