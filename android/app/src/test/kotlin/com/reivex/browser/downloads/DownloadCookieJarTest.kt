package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.URL

/** Per-job Set-Cookie jar scoping; pure, no network access. */
class DownloadCookieJarTest {
    @Test fun hostOnlyCookieStaysOnSetterHost() {
        val jar = DownloadCookieJar()
        jar.storeFrom(URL("https://playlist.example.com/master.m3u8"),
            listOf("signed=abc; Path=/; Secure"))
        assertEquals("signed=abc",
            jar.headerFor(URL("https://playlist.example.com/seg1.ts")))
        assertNull(jar.headerFor(URL("https://cdn.example.com/seg1.ts")))
        assertNull(jar.headerFor(URL("https://other.example.net/seg1.ts")))
    }

    @Test fun domainCookieReachesSiblingSegmentsSameRegistrable() {
        val jar = DownloadCookieJar()
        jar.storeFrom(URL("https://playlist.cdn.example.com/master.m3u8"),
            listOf("signed=abc; Domain=.cdn.example.com; Path=/; Secure"))
        assertEquals("signed=abc",
            jar.headerFor(URL("https://seg1.cdn.example.com/seg1.ts")))
        assertNull(jar.headerFor(URL("https://seg1.other.example.com/seg1.ts")))
        assertNull(jar.headerFor(URL("https://evil-example.com/seg1.ts")))
    }

    @Test fun domainOutsideSetterRegistrableIsRejected() {
        val jar = DownloadCookieJar()
        // A playlist must not plant cookies for an unrelated site, a
        // public suffix, or a sibling tenant under a private suffix.
        jar.storeFrom(URL("https://playlist.example.com/master.m3u8"),
            listOf("a=1; Domain=other.com; Path=/"))
        jar.storeFrom(URL("https://playlist.example.com/master.m3u8"),
            listOf("b=2; Domain=com; Path=/"))
        jar.storeFrom(URL("https://d111.cloudfront.net/master.m3u8"),
            listOf("c=3; Domain=cloudfront.net; Path=/"))
        jar.storeFrom(URL("https://site.example.com.br/master.m3u8"),
            listOf("d=4; Domain=com.br; Path=/"))
        assertNull(jar.headerFor(URL("https://other.com/")))
        assertNull(jar.headerFor(URL("https://d222.cloudfront.net/seg.ts")))
        assertNull(jar.headerFor(URL("https://anything.example.com.br/")))
    }

    @Test fun securePathExpiryAndDeletionAreHonored() {
        var now = 1_000_000L
        val jar = DownloadCookieJar { now }
        jar.storeFrom(URL("https://cdn.example.com/hls/master.m3u8"),
            listOf("s=1; Path=/hls; Secure", "t=2; Path=/; Max-Age=60"))
        // Secure cookie never goes to cleartext; path scope applies.
        assertEquals("t=2", jar.headerFor(URL("http://cdn.example.com/hls/seg.ts")))
        assertEquals("t=2", jar.headerFor(URL("https://cdn.example.com/other/seg.ts")))
        assertTrue(jar.headerFor(URL("https://cdn.example.com/hls/seg.ts"))!!
            .contains("s=1"))
        now += 61_000L
        assertFalse(jar.headerFor(URL("https://cdn.example.com/hls/seg.ts"))!!
            .contains("t=2"))
        // Max-Age=0 deletes.
        jar.storeFrom(URL("https://cdn.example.com/hls/master.m3u8"),
            listOf("s=; Path=/hls; Secure; Max-Age=0"))
        assertNull(jar.headerFor(URL("https://cdn.example.com/hls/seg.ts")))
    }

    @Test fun secureCookieFromCleartextAndBadPrefixesAreRejected() {
        val jar = DownloadCookieJar()
        jar.storeFrom(URL("http://cdn.example.com/master.m3u8"),
            listOf("s=1; Path=/; Secure"))
        jar.storeFrom(URL("https://cdn.example.com/master.m3u8"),
            listOf("__Host-x=1; Path=/hls; Secure", "__Secure-y=2; Path=/"))
        assertNull(jar.headerFor(URL("https://cdn.example.com/seg.ts")))
        jar.storeFrom(URL("https://cdn.example.com/master.m3u8"),
            listOf("__Host-ok=3; Path=/; Secure"))
        assertEquals("__Host-ok=3", jar.headerFor(URL("https://cdn.example.com/seg.ts")))
    }
}
