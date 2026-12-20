package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

/** SSRF / cleartext destination policy; pure, no network access. */
class DownloadNetworkPolicyTest {
    @Test fun privateAndSpecialIpv4AreNotPublic() {
        listOf(
            "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.1.1", "100.64.0.1", "0.0.0.0", "192.0.0.1", "192.0.2.1",
            "198.18.0.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "255.255.255.255",
        ).forEach {
            assertFalse(it, DownloadNetworkPolicy.isPublicAddress(InetAddress.getByName(it)))
            assertTrue(it, DownloadNetworkPolicy.isNonPublicLiteral(it))
        }
        listOf("8.8.8.8", "1.1.1.1", "172.32.0.1", "100.128.0.1", "192.169.0.1").forEach {
            assertTrue(it, DownloadNetworkPolicy.isPublicAddress(InetAddress.getByName(it)))
            assertFalse(it, DownloadNetworkPolicy.isNonPublicLiteral(it))
        }
    }

    @Test fun encodedLoopbackSpellingsAreCaught() {
        // inet_aton spellings resolvers accept for 127.0.0.1.
        listOf("2130706433", "0x7f000001", "0177.0.0.1", "127.1", "127.000.0.1").forEach {
            assertTrue(it, DownloadNetworkPolicy.isNonPublicLiteral(it))
        }
        assertTrue(DownloadNetworkPolicy.isNonPublicLiteral("localhost"))
        assertTrue(DownloadNetworkPolicy.isNonPublicLiteral("nas.local"))
        assertTrue(DownloadNetworkPolicy.isNonPublicLiteral("router.home.arpa"))
        assertFalse(DownloadNetworkPolicy.isNonPublicLiteral("cdn.example.com"))
    }

    @Test fun ipv6EmbeddingsOfPrivateIpv4AreNotPublic() {
        listOf(
            "::1", "fe80::1", "fd00::1", "fc00::1", "ff02::1", "2001:db8::1",
            "::ffff:127.0.0.1", "::ffff:192.168.0.1",
            "64:ff9b::a9fe:0101", // NAT64 embedding 169.254.1.1
            "2002:7f00:0001::1", // 6to4 embedding 127.0.0.1
            "2001:0000::1", // Teredo
        ).forEach {
            assertFalse(it, DownloadNetworkPolicy.isPublicAddress(InetAddress.getByName(it)))
        }
        assertTrue(DownloadNetworkPolicy.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
        assertTrue(DownloadNetworkPolicy.isPublicAddress(InetAddress.getByName("::ffff:8.8.8.8")))
    }

    @Test fun httpsManifestMayNameCleartextMediaSegments() {
        // Owner decision (2026-12-20): HTTP segments/variants of an HTTPS
        // playlist are allowed; the AES key path stays HTTPS-only via
        // DownloadHttp.validateSensitiveResourceUrl.
        DownloadNetworkPolicy.validateManifestResourceUrl(
            "https://cdn.example/master.m3u8", "https://media.example/seg1.ts",
        )
        DownloadNetworkPolicy.validateManifestResourceUrl(
            "https://cdn.example/master.m3u8", "http://media.example/seg1.ts",
        )
        assertTrue(runCatching {
            DownloadHttp.validateSensitiveResourceUrl(
                "https://cdn.example/master.m3u8", "http://media.example/key.bin",
            )
        }.isFailure)
        // An HTTP manifest the user chose keeps working, segments included.
        DownloadNetworkPolicy.validateManifestResourceUrl(
            "http://192.168.1.10:8096/master.m3u8", "http://192.168.1.10:8096/seg1.ts",
        )
    }

    @Test fun resolvingLocalLiteralIsRefusedWithoutDns() {
        assertTrue(runCatching {
            DownloadNetworkPolicy.resolvePublicAddresses("192.168.1.1")
        }.isFailure)
        assertEquals(
            "8.8.8.8",
            DownloadNetworkPolicy.resolvePublicAddresses("8.8.8.8").single().hostAddress,
        )
    }
}
