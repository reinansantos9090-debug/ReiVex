package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBloggerResolverTest {
    @Test fun embedOnlyBloggerVideo() {
        assertTrue(BrowserBloggerResolver.isEmbed("https://www.blogger.com/video.g?token=abc"))
        assertTrue(!BrowserBloggerResolver.isEmbed("https://example.com/video.g?token=abc"))
    }
    @Test fun parsesStreamsPlayUrl() {
        val html = """{"streams":[{"play_url":"https://rr1.googlevideo.com/videoplayback?itag=22\u0026mime=video%2Fmp4","format_id":22}]}"""
        val streams = BrowserBloggerResolver.parseStreams(html)
        assertEquals(1, streams.size)
        assertEquals("720p", streams[0].quality)
        assertTrue(streams[0].url.contains("itag=22&mime="))
    }
    @Test fun parsesGoogleVideoEscaped() {
        val text = """x https:\/\/rr1.googlevideo.com\/videoplayback?itag=18\u0026mime=video%2Fmp4 y"""
        val streams = BrowserBloggerResolver.parseGoogleVideo(text)
        assertEquals("360p", streams.single().quality)
    }
}
