package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadDomainConnectionRulesTest {
    private val codec = DownloadDomainConnectionRules

    @Test fun canonicalizesExactHostsAndRoundTripsInStableOrder() {
        val text = codec.encode(linkedMapOf("MÜNICH.Example." to 2, "EXAMPLE.org." to 16))
        assertEquals("example.org=16\nxn--mnich-kva.example=2", text)
        assertEquals(mapOf("example.org" to 16, "xn--mnich-kva.example" to 2), codec.parse(text))
        assertEquals(
            mapOf("example.org" to 16, "xn--mnich-kva.example" to 2),
            codec.parse("Münich.example=2\r\n\r\nEXAMPLE.org.=16\r\n"),
        )
    }

    @Test fun effectiveLimitIsTheSmallestPositiveExactOrFallbackCap() {
        val rules = codec.parse("examples.org=8\nxn--mnich-kva.example=2")!!
        assertEquals(4, codec.effectiveLimit("EXAMPLES.ORG.", 4, rules))
        assertEquals(8, codec.effectiveLimit("examples.org", 16, rules))
        assertEquals(2, codec.effectiveLimit("Münich.example", 0, rules))
        assertEquals(0, codec.effectiveLimit("one.examples.org", 0, rules))
        assertEquals(4, codec.effectiveLimit("examples.org.invalid", 4, rules))
        assertEquals(4, codec.effectiveLimit("[::1]", 4, rules))
        assertEquals(0, codec.effectiveLimit(null, 0, rules))
        assertEquals(4, codec.effectiveLimit("examples.org", 4, mapOf("examples.org" to 0)))
    }

    @Test fun rejectsAmbiguousSyntaxAndDuplicateNormalizedHosts() {
        val invalid = listOf(
            "https://example.org=1", "example.org:443=1", "example.org/path=1",
            "user@example.org=1", "*.example.org=1", "bad..example.org=1",
            "example.org=1\nEXAmple.org.=4", "xn--mnich-kva.example=1\nmünich.example=2",
            "example.org=+1", "example.org=01", "example.org= 1", "example.org=1 ",
            "example.org=1=2", "example.org=0", "example.org=-1", "example.org=3",
            "example.org=32", "example.org=٢", "example.org=2147483648",
        )
        for (raw in invalid) assertNull(raw, codec.parse(raw))
        assertNull(codec.encode(mapOf("example.org" to 2, "EXAMPLE.org." to 4)))
        assertNull(codec.encode(mapOf("example.org" to 0)))
    }

    @Test fun deniesOversizeBeforeAllocatingAResultAndKeepsEmptyDistinct() {
        assertEquals(emptyMap<String, Int>(), codec.parse(null))
        assertEquals(emptyMap<String, Int>(), codec.parse(" \r\n\t"))
        assertEquals("", codec.encode(emptyMap()))
        assertNull(codec.parse(" ".repeat(codec.MAX_ENCODED_CHARS + 1)))

        val max = (1..codec.MAX_RULES).associate { "host$it.example" to 2 }
        assertEquals(max, codec.parse(codec.encode(max)))
        val oversized = max + ("one-more.example" to 2)
        assertNull(codec.encode(oversized))
        assertNull(codec.parse(oversized.entries.joinToString("\n") { "${it.key}=${it.value}" }))

        val longHosts = (1..20).associate {
            "x$it.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(63)}.${"e".repeat(55)}" to 2
        }
        assertEquals(longHosts.entries.first().let { "${it.key}=${it.value}" }, codec.encode(longHosts.entries.first().toPair().let { mapOf(it) }))
        assertNull(codec.encode(longHosts))
        assertNull(codec.parse(longHosts.entries.joinToString("\n") { "${it.key}=${it.value}" }))
    }
}
