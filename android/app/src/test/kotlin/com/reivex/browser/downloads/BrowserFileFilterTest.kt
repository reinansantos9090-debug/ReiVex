package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserFileFilterTest {
    @Test fun groupsAdaptiveVideoAndKeepsOtherKindsInTheirOwnLists() {
        val kinds = listOf("audio","video","hls","dash","image","app","document","archive","file")
        assertEquals(kinds, kinds.filter(BrowserFileFilter.ALL::accepts))
        assertEquals(listOf("video","hls","dash"), kinds.filter(BrowserFileFilter.VIDEO::accepts))
        assertEquals(listOf("audio"), kinds.filter(BrowserFileFilter.AUDIO::accepts))
        assertEquals(listOf("image"), kinds.filter(BrowserFileFilter.IMAGE::accepts))
        assertEquals(listOf("app"), kinds.filter(BrowserFileFilter.APP::accepts))
        assertEquals(listOf("document"), kinds.filter(BrowserFileFilter.DOCUMENT::accepts))
        assertEquals(listOf("archive"), kinds.filter(BrowserFileFilter.ARCHIVE::accepts))
        assertEquals(listOf("file"), kinds.filter(BrowserFileFilter.FILE::accepts))
        assertTrue(BrowserFileFilter.ALL.accepts("future-format"))
    }
}
