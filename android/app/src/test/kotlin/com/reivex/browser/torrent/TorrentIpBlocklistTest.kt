package com.reivex.browser.torrent

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class TorrentIpBlocklistTest {
    private fun parse(text: String) = TorrentIpBlocklist.readDocument(text.byteInputStream())

    @Test fun numericRangesNormalizeAndMergeWithoutMixingFamilies() {
        val review = parse("""
            # list for a controlled fixture
            192.0.2.8 - 192.0.2.12
            192.0.2.5/30
            192.0.2.10
            192.0.2.3
            2001:db8::7/126
            2001:0db8::8-2001:db8::a
            2001:db8::ff # one unrelated address
        """.trimIndent().replace("\n", "\r\n"))
        assertEquals(7, review.linesWithRules)
        assertEquals(1, review.ipv4Count)
        assertEquals(2, review.ipv6Count)
        assertFalse(review.coversEntireFamily)
        assertEquals(listOf(
            "192.0.2.3-192.0.2.12", "2001:db8:0:0:0:0:0:4-2001:db8:0:0:0:0:0:a", "2001:db8:0:0:0:0:0:ff",
        ), review.rules.map { it.encoded() })
    }

    @Test fun allAddressRangesAndHighestEndpointsDoNotOverflow() {
        val all = parse("::/0\n0.0.0.0/0")
        assertTrue(all.coversEntireFamily)
        assertEquals(listOf("0.0.0.0-255.255.255.255", "0:0:0:0:0:0:0:0-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"),
            all.rules.map { it.encoded() })
        assertEquals(listOf("255.255.255.255", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"),
            parse("255.255.255.255/32\nffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff/128").rules.map { it.encoded() })
    }

    @Test fun mappedIpv6RemainsIpv6AndHexAndDottedFormsMatch() {
        val rules = parse("\uFEFF::FFFF:192.0.2.3\n::ffff:c000:0203\n192.0.2.3").rules
        assertEquals(listOf(32, 128), rules.map { it.first.width })
        assertEquals(listOf("192.0.2.3", "0:0:0:0:0:ffff:c000:203"), rules.map { it.encoded() })
    }

    @Test fun rejectsHostnamesAmbiguousIpv4Ipv6ZonesPortsAndUnrecognizedListFormats() {
        listOf(
            "peer.example.test", "http://192.0.2.1", "192.0.2.01", "0xc0000201", "192.2.1", "256.0.0.1",
            "192.0.2.1:6881", "192.0.2.1/33", "192.0.2.1/01", "192.0.2.1/ 24", "192.0.2.1-2001:db8::1",
            "192.0.2.5-192.0.2.4", "2001:db8::2-2001:db8::1", "2001:db8::/129", "::ffff:192.0.2.01",
            "2001:db8:::1", "2001:db8::1::2", "2001:db8::1:2:3:4:5:6", "fe80::1%wlan0", "[::1]:6881",
            "::g", "192.0.2.1-192.0.2.2,100,Example", "Example:192.0.2.1-192.0.2.2", "１９２.0.2.1",
            "192.0.2.1\u00a0", "192.0.2.1\u0000", "192.0.2.1/24/25",
        ).forEach { line ->
            val result = assertThrows(TorrentIpBlocklist.Invalid::class.java) { parse("2001:db8::1\n$line") }
            assertTrue(result.message.orEmpty().contains("linha 2"))
            assertFalse(result.message.orEmpty().contains(line))
        }
    }

    @Test fun rejectsEmptyMalformedOrOversizedInputAndCanBeCancelledWhileReading() {
        assertThrows(TorrentIpBlocklist.Invalid::class.java) { parse("# only comments\n\n") }
        assertThrows(TorrentIpBlocklist.Invalid::class.java) { parse("#" + "a".repeat(257)) }
        assertThrows(TorrentIpBlocklist.Invalid::class.java) {
            parse("\n".repeat(TorrentIpBlocklist.MAX_LINES) + "192.0.2.3")
        }
        assertThrows(TorrentIpBlocklist.Invalid::class.java) {
            parse("192.0.2.3\n".repeat(TorrentIpBlocklist.MAX_RULES + 1))
        }
        assertThrows(TorrentIpBlocklist.Invalid::class.java) {
            TorrentIpBlocklist.readDocument(ByteArrayInputStream(ByteArray(TorrentIpBlocklist.MAX_BYTES + 1)))
        }
        assertThrows(TorrentIpBlocklist.Invalid::class.java) {
            TorrentIpBlocklist.readDocument(ByteArrayInputStream(byteArrayOf(-1)))
        }
        val cancelled = IllegalStateException("cancel fixture")
        val result = assertThrows(IllegalStateException::class.java) {
            TorrentIpBlocklist.readDocument("192.0.2.3".byteInputStream()) { throw cancelled }
        }
        assertSame(cancelled, result)
    }
}
