package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSelectedTextSearchTest {
    @Test fun sanitizesPlainSelectionAndCapsByUnicodeCodePoint() {
        assertEquals("Selected phrase", BrowserSelectedTextSearch.sanitizeSelection("  Selected phrase  "))
        val capped = BrowserSelectedTextSearch.sanitizeSelection("a".repeat(499) + "😀" + "tail")!!
        assertEquals(500, capped.codePointCount(0, capped.length))
        assertTrue(capped.endsWith("😀"))
    }

    @Test fun rejectsCollapsedEmptyWhitespaceAndControlText() {
        assertNull(BrowserSelectedTextSearch.sanitizeSelection("selected", collapsed = true))
        assertNull(BrowserSelectedTextSearch.sanitizeSelection(null))
        assertNull(BrowserSelectedTextSearch.sanitizeSelection(" \t "))
        assertNull(BrowserSelectedTextSearch.sanitizeSelection("good\ntext"))
        assertNull(BrowserSelectedTextSearch.sanitizeSelection("bad\u0000text"))
    }

    @Test fun requestRequiresExplicitNormalContextAndSafeHttpDocumentUrl() {
        assertNull(begin(explicit = false))
        assertNull(begin(privateMode = true))
        assertNull(begin(url = "file:///private/page.html"))
        assertNull(begin(url = "https://user:password@example.org/page"))
        assertNull(begin(url = "https://example.org/with\ncontrol"))
        assertNull(begin(tabId = "", profileId = "normal"))
        assertNull(begin(epoch = -1))
        assertEquals("https://example.org/page?view=1", begin()!!.documentUrl)
    }

    @Test fun staleTabProfileEpochDocumentAndPrivateContextAreRejected() {
        val request = begin()!!
        val current = currentPage()
        assertTrue(BrowserSelectedTextSearch.isCurrentRequest(request, current))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(tabId = "other-tab")))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(profileId = "other-profile")))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(navigationEpoch = 8)))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(documentUrl = "https://example.org/next")))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(privateMode = true)))
        assertFalse(BrowserSelectedTextSearch.isCurrentRequest(request, current.copy(documentUrl = "file:///page")))
    }

    @Test fun queryIsReturnedOnlyAfterPreviewConfirmationOnFreshRequest() {
        val request = begin()!!
        val current = currentPage()
        assertNull(BrowserSelectedTextSearch.confirmedQuery(request, current, "search", false, false))
        assertNull(BrowserSelectedTextSearch.confirmedQuery(request, current.copy(navigationEpoch = 9), "search", false, true))
        assertNull(BrowserSelectedTextSearch.confirmedQuery(request, current, "search\nnow", false, true))
        assertEquals("search phrase", BrowserSelectedTextSearch.confirmedQuery(
            request, current, " search phrase ", false, true,
        ))
    }

    @Test fun extractionScriptOnlyReturnsBoundedRenderedSelectionAndRejectsProtectedContexts() {
        val script = BrowserSelectedTextSearch.extractionScript
        assertTrue(script.contains("window.top !== window.self"))
        assertTrue(script.contains("window.getSelection()"))
        assertTrue(script.contains("selection.toString()"))
        assertTrue(script.contains("range.intersectsNode(node)"))
        assertTrue(script.contains("inspected > 2048"))
        assertTrue(script.contains("codePoints < 500"))
        assertTrue(script.contains("'input'"))
        assertTrue(script.contains("'textarea'"))
        assertTrue(script.contains("'iframe'"))
        assertTrue(script.contains("contenteditable"))
        assertTrue(script.contains("aria-hidden"))
        assertFalse(script.contains(".value"))
        assertFalse(script.contains(".textContent"))
        assertFalse(script.contains(".innerText"))
        assertFalse(script.contains("clipboard"))
        assertFalse(script.contains("localStorage"))
    }

    private fun begin(
        tabId: String = "tab-a",
        profileId: String = "profile-a",
        epoch: Long = 7,
        url: String? = "https://example.org/page?view=1",
        privateMode: Boolean = false,
        explicit: Boolean = true,
    ) = BrowserSelectedTextSearch.beginRequest(tabId, profileId, epoch, url, privateMode, explicit)

    private fun currentPage(
        tabId: String = "tab-a",
        profileId: String = "profile-a",
        epoch: Long = 7,
        url: String? = "https://example.org/page?view=1",
        privateMode: Boolean = false,
    ) = BrowserSelectedTextSearch.CurrentPage(tabId, profileId, epoch, url, privateMode)
}
