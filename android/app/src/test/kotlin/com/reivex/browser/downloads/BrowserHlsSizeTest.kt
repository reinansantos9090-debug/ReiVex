package com.reivex.browser.downloads

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserHlsSizeTest {
    @Test fun estimatesRedirectedMasterUsingOnlyTwoPlaylists() = runBlocking {
        val source = "https://example.test/start/master.m3u8?token=demo"
        val calls = mutableListOf<String>()
        val result = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            assertFalse(sizeOnly)
            calls += url
            when (calls.size) {
                1 -> BrowserHlsSize.Reply(200, "https://cdn.example.test/path/master.m3u8",
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=2400000,AVERAGE-BANDWIDTH=1600000\n720.m3u8?token=child\n")
                2 -> BrowserHlsSize.Reply(200, url,
                    "#EXTM3U\n#EXTINF:10,\na.ts\n#EXTINF:15,\nb.ts\n#EXT-X-ENDLIST\n")
                else -> error("Unexpected request")
            }
        })
        assertEquals(listOf(source, "https://cdn.example.test/path/720.m3u8?token=child"), calls)
        assertEquals(5_000_000L, result.bytes)
        assertFalse(result.exact)
    }

    @Test fun distinguishesRejectedPlaylistAndCancelsStalledMetadata() = runBlocking {
        val source = "https://example.test/master.m3u8"
        val denied = BrowserHlsSize.inspect(source, fetch = { url, _ -> BrowserHlsSize.Reply(403, url) })
        assertEquals("signed-http-403", denied.source)
        var cancelled = false
        val stalled = BrowserHlsSize.inspect(source, budgetMs = 100, fetch = { _, _ ->
            try { awaitCancellation() } finally { cancelled = true }
        })
        assertTrue(cancelled)
        assertEquals("hls-preview-timeout", stalled.source)
    }

    @Test fun mediaPlaylistSamplesHeadersButNotStreamingOrInvalidContent() = runBlocking {
        val source = "https://example.test/path/index.m3u8"
        val finished = "#EXTM3U\n#EXTINF:5,\na.ts\n#EXTINF:5,\nb.ts\n#EXT-X-ENDLIST\n"
        val result = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            if (url == source) {
                assertFalse(sizeOnly)
                BrowserHlsSize.Reply(200, url, finished)
            } else {
                assertTrue(sizeOnly)
                BrowserHlsSize.Reply(206, url, length = 500_000)
            }
        })
        assertEquals(1_000_000L, result.bytes)
        assertFalse(result.exact)
        val live = BrowserHlsSize.inspect(source, fetch = { url, sizeOnly ->
            assertFalse(sizeOnly)
            BrowserHlsSize.Reply(200, url, finished.substringBefore("#EXT-X-ENDLIST"))
        })
        assertEquals("hls-preview-live", live.source)
    }
}
