package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserPlaylistPrefixTest {
    @Test fun dropsOnlyThePossiblyTruncatedLastLineOfAPrefix() {
        val text = "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1280x720\n720.m3u8\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080\n1080.m3"
        assertTrue(browserPlaylistText(text, 206, "bytes 0-65535/79000").orEmpty().endsWith("1920x1080\n"))
        assertEquals(text, browserPlaylistText(text, 200, null))
        assertEquals(text, browserPlaylistText(text, 206, "bytes 0-99/100"))
        assertNull(browserPlaylistText(text, 206, "bytes 7-99/100"))
        assertNull(browserPlaylistText(text, 206, null))
    }
}
