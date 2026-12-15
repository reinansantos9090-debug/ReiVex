package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.net.URL

/** Pure protocol contract tests; no emulator or new test infrastructure. */
class DownloadHttpPolicyTest {
    @Test fun validatesExactResumeRange() {
        assertEquals(DownloadHttp.Range(1024,2047,4096),DownloadHttp.range("bytes 1024-2047/4096"))
        assertNull(DownloadHttp.range("bytes 2048-1024/4096"))
        assertNull(DownloadHttp.range("bytes 1024-4096/4096"))
        assertNull(DownloadHttp.range("bytes 0-9/*"))
        assertNull(DownloadHttp.range("bytes 0-9223372036854775808/99"))
    }
    @Test fun originIncludesSchemeHostAndEffectivePort() {
        assertTrue(DownloadHttp.sameOrigin(URL("https://example.com/a"),URL("https://example.com:443/b")))
        assertFalse(DownloadHttp.sameOrigin(URL("https://example.com/a"),URL("http://example.com/a")))
        assertFalse(DownloadHttp.sameOrigin(URL("https://example.com/a"),URL("https://cdn.example.com/a")))
        assertFalse(DownloadHttp.sameOrigin(URL("https://example.com/a"),URL("https://example.com:8443/a")))
    }
    @Test fun onlyRecognizedMediaGetsTheHttpsDowngradeCompatibilityException() {
        assertTrue(DownloadHttp.isLikelyMediaResource(
            "https://cdn.example/episode.mp4?token=opaque", "episode.mp4", "application/octet-stream", false,
        ))
        assertTrue(DownloadHttp.isLikelyMediaResource(
            "https://cdn.example/get?id=opaque", "download.bin", "video/mp2t", false,
        ))
        assertTrue(DownloadHttp.isLikelyMediaResource(
            "https://cdn.example/get?id=opaque", "download.bin", "application/octet-stream", true,
        ))
        assertFalse(DownloadHttp.isLikelyMediaResource(
            "https://cdn.example/archive.zip?token=opaque", "archive.zip", "application/octet-stream", false,
        ))
        assertFalse(DownloadHttp.isLikelyMediaResource(
            "https://cdn.example/document.pdf", "document.pdf", "application/pdf", false,
        ))
    }

    @Test fun encryptionKeysFromHttpsPlaylistsMustStayOnHttps() {
        DownloadHttp.validateSensitiveResourceUrl(
            "https://cdn.example/master.m3u8?token=opaque",
            "https://keys.example/episode.key?signature=opaque",
        )
        assertTrue(runCatching {
            DownloadHttp.validateSensitiveResourceUrl(
                "https://cdn.example/master.m3u8",
                "http://keys.example/episode.key",
            )
        }.isFailure)
        DownloadHttp.validateSensitiveResourceUrl(
            "http://cdn.example/master.m3u8",
            "http://cdn.example/episode.key",
        )
        assertFalse(DownloadHttp.canFollowRedirect(
            URL("https://keys.example/episode.key"),
            URL("http://keys.example/episode.key"),
            allowMediaHttpDowngrade = false,
        ))
    }

    @Test fun rejectsNonHttpCredentialsAndHeaderInjectionInUrl() {
        listOf("file:///private/video.mp4","javascript:alert(1)","https://user:password@example.com/a","https://example.com/a\r\nX-Test: x").forEach {
            assertTrue(runCatching { DownloadHttp.validateUrl(it) }.isFailure)
        }
        assertEquals("example.com",DownloadHttp.validateUrl("https://example.com/file.mp4?token=example").host)
    }
}
