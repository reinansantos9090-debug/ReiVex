package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.URL

/** Cross-origin CDN header forwarding; pure, no network access. */
class DownloadCdnHeadersTest {
    private fun sent(
        origin: String,
        target: String,
        headers: Map<String, String>,
        provider: ((String) -> String?)? = { null },
        jar: DownloadCookieJar? = null,
        allowCdnHeaders: Boolean = true,
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        DownloadHttp.applySessionHeaders(URL(origin), URL(target), headers, provider,
            { key, value -> result[key] = value }, cookieJar = jar,
            allowCrossOriginCdnHeaders = allowCdnHeaders)
        return result
    }

    private val captured = mapOf(
        "User-Agent" to "PlayerUA",
        "Referer" to "https://site.example/watch/ep1?token=page-secret#frag",
        "Origin" to "https://site.example",
        "Authorization" to "Bearer secret",
        "Cookie" to "session=secret",
        "X-Playback-Id" to "abc",
        "X-Api-Key" to "key-secret",
        "X-Auth-Token" to "token-secret",
    )

    @Test fun crossSiteCdnGetsOriginRefererPathAndSafeCustomOnly() {
        val result = sent(
            "https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts",
            captured,
        )
        assertEquals("PlayerUA", result["User-Agent"])
        assertEquals("https://site.example", result["Origin"])
        // Path yes, page query/fragment (possible tokens) never.
        assertEquals("https://site.example/watch/ep1", result["Referer"])
        assertEquals("abc", result["X-Playback-Id"])
        // Credentials never cross origins; credential-like custom headers
        // never cross registrable domains.
        assertNull(result["Authorization"])
        assertNull(result["Cookie"])
        assertNull(result["X-Api-Key"])
        assertNull(result["X-Auth-Token"])
    }

    @Test fun sameRegistrableCdnGetsCredentialLikeCustomButNotAuthorization() {
        val result = sent(
            "https://site.example/master.m3u8",
            "https://seg.cdn.site.example/seg1.ts",
            captured,
        )
        assertEquals("key-secret", result["X-Api-Key"])
        assertEquals("token-secret", result["X-Auth-Token"])
        assertNull(result["Authorization"])
        assertNull(result["Cookie"])
    }

    @Test fun originDerivedFromRefererAndWithheldOnDowngrade() {
        val noOrigin = captured - "Origin"
        val derived = sent("https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts", noOrigin)
        assertEquals("https://site.example", derived["Origin"])
        // HTTPS page identity is not revealed to a cleartext segment.
        val downgrade = sent("https://site.example/master.m3u8",
            "http://cdn.other.net/seg1.ts", captured)
        assertNull(downgrade["Origin"])
        assertNull(downgrade["Referer"])
        // Malformed captured Origin falls back to the page origin.
        val malformed = sent("https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts",
            captured + ("Origin" to "https://site.example/path?x=1"))
        assertEquals("https://site.example", malformed["Origin"])
    }

    @Test fun jarCookieMergesAndShadowsProviderCookie() {
        val jar = DownloadCookieJar()
        jar.storeFrom(URL("https://playlist.cdn.example.com/master.m3u8"),
            listOf("signed=fresh; Domain=.cdn.example.com; Path=/; Secure"))
        val result = sent(
            "https://site.example/master.m3u8",
            "https://seg.cdn.example.com/seg1.ts",
            captured,
            provider = { "signed=stale; profile=1" },
            jar = jar,
        )
        assertEquals("signed=fresh; profile=1", result["Cookie"])
        // The same jar sends nothing to an unrelated host.
        val elsewhere = sent(
            "https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts",
            captured,
            provider = { null },
            jar = jar,
        )
        assertNull(elsewhere["Cookie"])
    }

    @Test fun crossOriginRedirectTargetGetsNoCdnHeaders() {
        // Same request as the derived-resource case, but after a redirect:
        // Origin, Referer path and custom headers must not leak to a
        // target chosen by a server response. Only the conservative set
        // (User-Agent + Referer root) survives, as before this change.
        val result = sent(
            "https://site.example/master.m3u8",
            "https://redirected.other.net/seg1.ts",
            captured,
            allowCdnHeaders = false,
        )
        assertEquals("PlayerUA", result["User-Agent"])
        assertEquals("https://site.example/", result["Referer"])
        assertNull(result["Origin"])
        assertNull(result["X-Playback-Id"])
        assertNull(result["Authorization"])
        assertNull(result["Cookie"])
    }

    @Test fun cdnHeadersOnlyOnInitialDerivedResource() {
        assertTrue(DownloadHttp.cdnHeadersAllowed(redirects = 0, derivedCrossHost = true))
        // Cross-origin redirect: never.
        assertFalse(DownloadHttp.cdnHeadersAllowed(redirects = 1, derivedCrossHost = true))
        assertFalse(DownloadHttp.cdnHeadersAllowed(redirects = 3, derivedCrossHost = false))
        // Direct/same-host first request is not a manifest-named resource.
        assertFalse(DownloadHttp.cdnHeadersAllowed(redirects = 0, derivedCrossHost = false))
    }

    @Test fun transportAndForwardingHeadersNeverForwardedCrossOrigin() {
        val result = sent(
            "https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts",
            captured + mapOf(
                "X-Forwarded-For" to "203.0.113.9",
                "Forwarded" to "for=203.0.113.9",
                "If-None-Match" to "\"etag\"",
                "Proxy-Authorization" to "Basic secret",
                "Host" to "site.example",
            ),
        )
        assertNull(result["X-Forwarded-For"])
        assertNull(result["Forwarded"])
        assertNull(result["If-None-Match"])
        assertNull(result["Proxy-Authorization"])
        assertNull(result["Host"])
    }

    @Test fun browserFetchMetadataNeverReplayedByDownloadClient() {
        // Sec-Fetch-*/Sec-CH-* describe a WebView fetch context; replaying
        // them from the download connection is exactly the mismatch CDN
        // anti-bot gates refuse. Same-origin and cross-origin alike.
        val withBrowserMeta = captured + mapOf(
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "cross-site",
            "Sec-CH-UA" to "\"Chromium\"",
            "Priority" to "u=1, i",
        )
        val cross = sent("https://site.example/master.m3u8",
            "https://cdn.other.net/seg1.ts", withBrowserMeta)
        assertNull(cross["Sec-Fetch-Dest"])
        assertNull(cross["Sec-Fetch-Mode"])
        assertNull(cross["Sec-Fetch-Site"])
        assertNull(cross["Sec-CH-UA"])
        assertNull(cross["Priority"])
        val same = sent("https://site.example/master.m3u8",
            "https://site.example/seg1.ts", withBrowserMeta)
        assertNull(same["Sec-Fetch-Dest"])
        assertNull(same["Sec-CH-UA"])
        assertNull(same["Priority"])
    }
}
