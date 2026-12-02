package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserP0NavigationTest {
    @Test fun searchEngineOnlyChangesSearches() {
        assertEquals("https://duckduckgo.com/?q=C%2B%2B+%26+Kotlin", BrowserAddress.resolve("C++ & Kotlin", BrowserSearchEngine.DUCKDUCKGO))
        assertEquals("https://www.bing.com/search?q=caf%C3%A9", BrowserAddress.resolve("café", BrowserSearchEngine.BING))
        assertEquals("https://example.com/res", BrowserAddress.resolve("example.com/res", BrowserSearchEngine.BING))
        assertNull(BrowserAddress.resolve("file:///sdcard/doc", BrowserSearchEngine.BING))
    }

    @Test fun unknownPreferenceKeepsGoogleDefault() {
        assertEquals(BrowserSearchEngine.GOOGLE, BrowserSearchEngine.fromId("other"))
        assertEquals(BrowserSearchEngine.BING, BrowserSearchEngine.fromId("bing"))
    }

    @Test fun recentlyClosedTabsAreBoundedAndReopenMostRecentFirst() {
        val closed = RecentlyClosedBrowserPages(2)
        closed.record("https://example.com/a")
        closed.record("https://example.com/b")
        closed.record("https://example.com/c")
        closed.record("")
        closed.record("file:///private")
        assertEquals("https://example.com/c", closed.takeLatest())
        assertEquals("https://example.com/b", closed.takeLatest())
        assertNull(closed.takeLatest())
    }

    @Test fun recoveryDoesNotRetainDuplicateEntriesOrUserInfo() {
        val closed = RecentlyClosedBrowserPages()
        closed.record("https://example.com/a")
        closed.record("https://example.com/b")
        closed.record("https://example.com/a")
        closed.record("https://name:secret@example.com/c")
        assertEquals("https://example.com/a", closed.takeLatest())
        assertEquals("https://example.com/b", closed.takeLatest())
        assertNull(closed.takeLatest())
    }
}
