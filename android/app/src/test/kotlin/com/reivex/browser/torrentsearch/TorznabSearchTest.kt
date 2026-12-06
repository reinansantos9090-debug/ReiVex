package com.reivex.browser.torrentsearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class TorznabSearchTest {
    @Test fun buildsOneExplicitGenericSearchAndRemovesEmbeddedKey() {
        val url = TorznabSearch.buildSearchUrl(
            "https://indexer.example/torznab/api?apikey=old&t=caps",
            "blue sky",
            "secret&key",
        )
        assertEquals("search", url.queryParameter("t"))
        assertEquals("blue sky", url.queryParameter("q"))
        assertEquals("1", url.queryParameter("extended"))
        assertEquals("secret&key", url.queryParameter("apikey"))
        assertEquals(1, url.queryParameterValues("apikey").size)
    }

    @Test fun requiresExplicitApiEndpointAndProtectsCredentials() {
        listOf("", "file:///tmp/api", "https://user:pass@example.org/api", "https://example.org/search", "https://example.org/api#frag")
            .forEach { value -> assertRejected { TorznabSearch.buildSearchUrl(value, "query") } }
        assertRejected { TorznabSearch.buildSearchUrl("http://provider.example/api", "query", "private-key") }
        assertEquals("http", TorznabSearch.buildSearchUrl("http://localhost:8080/api", "query").scheme)
    }

    @Test fun acceptsOnlyMagnetUriWithSingleValidBitTorrentInfoHash() {
        val valid = "magnet:?xt=urn:btih:${"a".repeat(40)}&dn=example"
        assertEquals(valid, TorznabSearch.validateMagnet(valid))
        listOf(
            "https://example.org/file.torrent",
            "magnet:?xt=urn:btih:bad",
            "magnet:?xt=urn:btih:${"a".repeat(40)}&xt=urn:btih:${"b".repeat(40)}",
            "magnet://attacker/path?xt=urn:btih:${"a".repeat(40)}",
            "magnet:?xt=urn:btih:${"a".repeat(40)}#fragment",
        ).forEach { assertNull(TorznabSearch.validateMagnet(it)) }
    }

    @Test fun parsesOnlySafeMagnetItemsFromTorznabRss() {
        val feed = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss xmlns:torznab="http://torznab.com/schemas/2015/feed"><channel>
              <item><title>Release A</title><link>magnet:?xt=urn:btih:${"a".repeat(40)}</link></item>
              <item><title>Unsafe URL</title><link>https://tracker.invalid/file.torrent</link></item>
              <item><title>Attribute link</title><torznab:attr name="magneturl" value="magnet:?xt=urn:btih:${"b".repeat(40)}"/></item>
              <item><title>Invalid magnet</title><link>magnet:?xt=urn:btih:invalid</link></item>
            </channel></rss>
        """.trimIndent().toByteArray()
        val results = TorznabSearch.parseResults(feed)
        assertEquals(listOf("Release A", "Attribute link"), results.map { it.title })
        assertTrue(results.all { it.magnetUri.startsWith("magnet:") })
    }

    @Test fun rejectsDtdAndCapsResultCount() {
        val xxe = """<!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&x;</title></item></channel></rss>"""
        assertRejected { TorznabSearch.parseResults(xxe.toByteArray()) }
        val tooMany = buildString {
            append("<rss><channel>")
            repeat(TorznabSearch.MAX_RESULTS + 1) { append("<item><title>x</title></item>") }
            append("</channel></rss>")
        }
        assertRejected { TorznabSearch.parseResults(tooMany.toByteArray()) }
        assertRejected { TorznabSearch.parseResults(ByteArray(TorznabSearch.MAX_RESPONSE_BYTES + 1)) }
    }

    private fun assertRejected(block: () -> Any?) {
        var rejected = false
        try { block() } catch (_: IllegalArgumentException) { rejected = true } catch (_: Exception) { rejected = true }
        assertTrue("Expected invalid input to be rejected", rejected)
    }
}
