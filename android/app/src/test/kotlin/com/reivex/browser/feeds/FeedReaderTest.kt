package com.reivex.browser.feeds

import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class FeedReaderTest {
    @Test fun parsesRssItemsAndEnclosure() {
        val parsed = FeedParser.parse("""<?xml version="1.0"?><rss version="2.0"><channel><title>Audio feed</title><item><title>Episode 1</title><description>Details</description><link>https://example.org/post/1</link><enclosure url="https://cdn.example.org/e1.mp3" type="audio/mpeg"/><pubDate>Mon, 01 Dec 2025 10:00:00 GMT</pubDate></item></channel></rss>""")
        assertEquals("Audio feed", parsed.title)
        assertEquals(1, parsed.entries.size)
        assertEquals("Episode 1", parsed.entries[0].title)
        assertEquals("https://cdn.example.org/e1.mp3", parsed.entries[0].enclosureUrl)
        assertEquals("audio/mpeg", parsed.entries[0].enclosureMime)
    }

    @Test fun parsesAtomLinksAndEscapedMarkup() {
        val parsed = FeedParser.parse("""<feed xmlns="http://www.w3.org/2005/Atom"><title>Updates</title><entry><title>New release</title><summary>Useful &amp; safe</summary><link rel="alternate" href="https://example.org/post"/><link rel="enclosure" href="https://cdn.example.org/file.zip" type="application/zip"/><updated>2025-12-01T10:00:00Z</updated></entry></feed>""")
        assertEquals("https://example.org/post", parsed.entries.single().link)
        assertEquals("https://cdn.example.org/file.zip", parsed.entries.single().enclosureUrl)
        assertEquals("Useful & safe", parsed.entries.single().summary)
    }

    @Test fun rejectsDtdAndExternalEntities() {
        val malicious = """<!DOCTYPE feed [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><title>&x;</title></channel></rss>"""
        try {
            FeedParser.parse(malicious)
            fail("DTD should be rejected")
        } catch (_: Exception) { }
    }

    @Test fun rejectsLocalAddressesAndCredentials() {
        listOf("http://localhost/feed.xml", "http://127.0.0.1/feed", "https://user:pass@example.org/feed", "file:///etc/passwd").forEach { address ->
            try { validateFeedUrl(address); fail("Expected rejection for $address") } catch (_: IllegalArgumentException) { }
        }
        assertEquals("https://feeds.example.org/rss", validateFeedUrl("https://feeds.example.org/rss"))
    }

    @Test fun includeAndExcludeRulesArePredictable() {
        val includeWinsOnlyWhenItMatchesAndExclusionAlwaysBlocks = FeedRules(listOf("release", "patch"), listOf("beta"))
        assertTrue(includeWinsOnlyWhenItMatchesAndExclusionAlwaysBlocks.accepts(FeedEntry("1", "s", "feed", "Release 2", "stable", null, null, null, null)))
        assertFalse(includeWinsOnlyWhenItMatchesAndExclusionAlwaysBlocks.accepts(FeedEntry("2", "s", "feed", "Release beta", "candidate", null, null, null, null)))
        assertFalse(includeWinsOnlyWhenItMatchesAndExclusionAlwaysBlocks.accepts(FeedEntry("3", "s", "feed", "Other", "text", null, null, null, null)))
    }

    @Test fun preservesEncodingDeclaredByTheTransportedXml() {
        for (charset in listOf(Charsets.UTF_16, Charsets.ISO_8859_1)) {
            val xml = """<?xml version="1.0" encoding="${charset.name()}"?><rss><channel><title>Ciência</title><item><title>Áudio</title></item></channel></rss>"""
            val parsed = FeedParser.parse(xml.toByteArray(charset))
            assertEquals("Ciência", parsed.title)
            assertEquals("Áudio", parsed.entries.single().title)
        }
    }
}
