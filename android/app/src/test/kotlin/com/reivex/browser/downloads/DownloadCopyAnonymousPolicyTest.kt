package com.reivex.browser.downloads

import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadCopyAnonymousPolicyTest {
    @Test fun copyNeverOpensBrowserCookieProviderForInitialOrRedirectedRequests() = runBlocking {
        var resolutions = 0
        val anonymous = downloadCopyCookieProvider(true) {
            resolutions++
            { "mock=existing" }
        }
        assertNull(anonymous("https://example.test/file.zip"))
        assertNull(anonymous("https://redirected.example.test/file.zip"))
        val source = URL("https://example.test/file.zip")
        for (target in listOf(source, URL("https://redirected.example.test/file.zip"))) {
            val used = mutableMapOf<String, String>()
            DownloadHttp.applySessionHeaders(source, target, emptyMap(), anonymous, { name, value ->
                used[name.lowercase()] = value
            })
            assertFalse("cookie" in used)
            assertFalse("authorization" in used)
        }
        assertEquals(0, resolutions)
        val legacy = downloadCopyCookieProvider(false) {
            resolutions++
            { "mock=existing" }
        }
        assertEquals("mock=existing", legacy("https://example.test/file.zip"))
        assertEquals(1, resolutions)
    }

    @Test fun explicitCopySourceRejectsKnownCredentialsAndManifests() {
        val direct = "https://example.test/file.mp4"
        requireDownloadCopyDirectSource(direct, false, false, false)
        for (url in listOf("$direct?token=sample", "$direct#sample", "https://example.test/playlist%2Em3u8",
            "https://example.test/video.MPD", "https://name:password@example.test/file.zip")) {
            assertThrows(IllegalArgumentException::class.java) {
                requireDownloadCopyDirectSource(url, false, false, false)
            }
        }
        for ((headers, bound, adaptive) in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
            assertThrows(IllegalArgumentException::class.java) {
                requireDownloadCopyDirectSource(direct, headers, bound, adaptive)
            }
        }
    }
}
