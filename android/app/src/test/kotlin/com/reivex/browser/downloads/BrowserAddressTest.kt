package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserAddressTest {
    @Test fun searchesWordsAndPhrasesInsteadOfInventingDomains() {
        assertEquals("https://www.google.com/search?q=google",BrowserAddress.resolve("google"))
        assertEquals("https://www.google.com/search?q=animefire",BrowserAddress.resolve("animefire/"))
        assertEquals("https://www.google.com/search?q=One+Piece",BrowserAddress.resolve("One Piece"))
        assertEquals("https://www.google.com/search?q=google",BrowserAddress.resolve("https://google/"))
    }

    @Test fun navigatesToActualWebHosts() {
        assertEquals("https://animesonline.io/",BrowserAddress.resolve("https://animesonline.io/"))
        assertEquals("https://animefire.cv/",BrowserAddress.resolve("animefire.cv/"))
        assertEquals("https://www.google.com",BrowserAddress.resolve("www.google.com"))
        assertEquals("http://localhost:8080/",BrowserAddress.resolve("http://localhost:8080/"))
    }

    @Test fun rejectsUnsafeOrEmptySchemes() {
        assertNull(BrowserAddress.resolve("javascript:alert(1)"))
        assertNull(BrowserAddress.resolve("file:///sdcard/video.mp4"))
        assertNull(BrowserAddress.resolve("ftp://example.com"))
        assertNull(BrowserAddress.resolve(""))
    }
    @Test fun customSearchRequiresOneSafeHttpsQueryPlaceholder() {
        val template = "https://search.example/find?q={query}"
        assertEquals(template, BrowserCustomSearchProvider.validate(template))
        assertNull(BrowserCustomSearchProvider.validate("http://search.example/?q={query}"))
        assertNull(BrowserCustomSearchProvider.validate("https://user:pass@search.example/?q={query}"))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/#frag?q={query}"))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/?q={query}&x={query}"))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/?q=%s"))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/{query}?q=x"))
    }

    @Test fun customSearchEncodesTermsAndRejectsOverlongValues() {
        val template = "https://search.example/?q={query}"
        assertEquals(
            "https://search.example/?q=C%2B%2B+%26+Kotlin",
            BrowserCustomSearchProvider.search(template, "C++ & Kotlin"),
        )
        assertNull(BrowserCustomSearchProvider.search(template, "x".repeat(2049)))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/?q={query}".repeat(100)))
    }

    @Test fun customSearchOnlyChangesSearchResolution() {
        val template = "https://search.example/?q={query}"
        assertEquals("https://search.example/?q=two+words",
            BrowserAddress.resolve("two words", BrowserSearchEngine.BING, template))
        assertEquals("https://existing.example/path",
            BrowserAddress.resolve("https://existing.example/path", BrowserSearchEngine.BING, template))
    }
    @Test fun invalidCustomQueriesNeverSilentlyUseAnotherProvider() {
        assertNull(BrowserAddress.resolve("x".repeat(2049), BrowserSearchEngine.GOOGLE, "https://search.example/?q={query}"))
        assertNull(BrowserCustomSearchProvider.validate("https://search.example/?{query}=fixed"))
        assertNull(BrowserCustomSearchProvider.validate("https://{query}.example/?q=fixed"))
    }
}
