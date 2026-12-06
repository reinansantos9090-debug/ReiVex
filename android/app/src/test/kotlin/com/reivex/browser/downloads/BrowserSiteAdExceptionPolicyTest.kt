package com.reivex.browser.downloads

import io.github.edsuns.adblockclient.ResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSiteAdExceptionPolicyTest {
    @Test fun normalizesInputToExactHttpsOriginAndRejectsUnsafeSchemes() {
        val updated = BrowserSiteAdExceptionPolicy.change(
            emptySet(), "https://Example.org:443/watch?token=private#part", true,
        )
        assertEquals(setOf("https://example.org"), updated)
        assertEquals(updated, BrowserSiteAdExceptionPolicy.change(updated, "http://example.org", true))
        assertEquals(updated, BrowserSiteAdExceptionPolicy.change(updated, "https://user:pw@example.org", true))
        assertEquals(updated, BrowserSiteAdExceptionPolicy.change(updated, "file:///tmp/page", true))
    }

    @Test fun bypassAppliesOnlyToExactOriginInSelectedNormalProfileAndEligibleSubresources() {
        val exceptionMap = mapOf(
            "default" to setOf("https://example.org"),
            "work" to setOf("https://work.example.org"),
        )
        assertTrue(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.SCRIPT, exceptionMap,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "work", false, "https://example.org/article", ResourceType.SCRIPT, exceptionMap,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://sub.example.org/article", ResourceType.IMAGE, exceptionMap,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org:8443/article", ResourceType.IMAGE, exceptionMap,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.SCRIPT, exceptionMap,
            initiatorUrl = "https://embedded.example.net/frame",
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "http://example.org/article", ResourceType.IMAGE, exceptionMap,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", true, "https://example.org/article", ResourceType.SCRIPT, exceptionMap,
        ))
    }

    @Test fun exceptionsNeverBypassDocumentFrameOrPopupFiltering() {
        val entries = mapOf("default" to setOf("https://example.org"))
        listOf(ResourceType.DOCUMENT, ResourceType.SUBDOCUMENT, ResourceType.POPUP).forEach { type ->
            assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
                "default", false, "https://example.org/article", type, entries,
            ))
        }
    }

    @Test fun ambiguousRequestsDoNotBypassFiltering() {
        val entries = mapOf("default" to setOf("https://example.org"))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.SCRIPT, entries,
            initiatorUrl = null,
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.UNKNOWN, entries,
        ))
        for (destination in listOf(null, "", "empty", "iframe", "document")) {
            assertFalse(BrowserSiteAdExceptionPolicy.isKnownSubresourceDestination(destination))
        }
        assertTrue(BrowserSiteAdExceptionPolicy.isKnownSubresourceDestination("image"))
    }

    @Test fun removingAnExceptionRestoresFilteringForThatOrigin() {
        val withException = setOf("https://example.org")
        val withoutException = BrowserSiteAdExceptionPolicy.change(withException, "https://example.org", false)
        assertTrue(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.SCRIPT,
            mapOf("default" to withException),
        ))
        assertFalse(BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
            "default", false, "https://example.org/article", ResourceType.SCRIPT,
            mapOf("default" to withoutException),
        ))
    }

    @Test fun storedEntriesAreStrictlyValidatedAndBoundedAndCanBeRevoked() {
        val dirty = setOf(
            "https://Example.org", "https://example.org/path", "http://bad.example", "https://user:pw@bad.example",
        )
        assertEquals(emptySet<String>(), BrowserSiteAdExceptionPolicy.canonicalize(dirty))
        val entries = (1..BrowserSiteAdExceptionPolicy.MAX_ORIGINS)
            .map { "https://site$it.example" }.toSet()
        assertEquals(entries, BrowserSiteAdExceptionPolicy.change(entries, "https://extra.example", true))
        val removed = BrowserSiteAdExceptionPolicy.change(entries, "https://site1.example", false)
        assertEquals(entries.size - 1, removed.size)
        assertFalse("https://site1.example" in removed)
    }
}
