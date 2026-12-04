package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class SmartDownloadActionsTest {
    @Test fun onlyUnambiguousPagesOpenInBrowser() {
        assertEquals(CopiedLinkAction.BROWSER, copiedLinkAction("https://example.org/index.html", true, false))
        assertEquals(CopiedLinkAction.BROWSER, copiedLinkAction("https://example.org/", true, true))
        assertEquals(CopiedLinkAction.REVIEW, copiedLinkAction("https://example.org/?token=secret", true, true))
        assertEquals(CopiedLinkAction.REVIEW, copiedLinkAction("https://example.org/api/download", true, true))
    }

    @Test fun skipEditorDoesNotApplyToAmbiguousOrSensitiveLinks() {
        assertEquals(CopiedLinkAction.QUEUE, copiedLinkAction("https://example.org/book.pdf", true, true))
        listOf("http://example.org/book.pdf", "https://example.org/book.pdf?token=x",
            "https://example.org/app.apk", "https://example.org/index.m3u8",
            "https://example.org/file.torrent", "https://u:p@example.org/book.pdf",
            "file:///tmp/book.pdf").forEach {
            assertEquals(it, CopiedLinkAction.REVIEW, copiedLinkAction(it, false, true))
        }
        assertEquals(CopiedLinkAction.REVIEW, copiedLinkAction("https://example.org/book.pdf", false, false))
    }

    @Test fun usesNewNameOnlyForKnownDifferentSizes() {
        val rows = listOf("book.PDF" to 20L, "book (2).pdf" to 10L)
        assertEquals("book (3).pdf", smartDistinctFilename("book.pdf", 10L, rows))
        assertEquals("book.pdf", smartDistinctFilename("book.pdf", null, rows))
        assertEquals("book.pdf", smartDistinctFilename("book.pdf", 20L, rows))
        assertEquals("book.pdf", smartDistinctFilename("book.pdf", 10L, listOf("book.pdf" to null)))
    }

    @Test fun wifiUsesTransportNotBillingClassification() {
        assertEquals(DownloadRequirement.WIFI, blockedDownloadRequirement(false, true, false, false, true, false))
        assertEquals(null, blockedDownloadRequirement(false, false, false, false, true, true))
        assertEquals(DownloadRequirement.UNMETERED, blockedDownloadRequirement(true, false, false, false, true, true))
    }
}
