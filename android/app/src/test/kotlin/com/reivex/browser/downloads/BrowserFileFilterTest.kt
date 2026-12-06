package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserFileFilterTest {
    @Test fun groupsAdaptiveVideoAndKeepsOtherKindsInTheirOwnLists() {
        val kinds = listOf("audio","video","hls","dash","file")
        assertEquals(kinds, kinds.filter(BrowserFileFilter.ALL::accepts))
        assertEquals(listOf("video","hls","dash"), kinds.filter(BrowserFileFilter.VIDEO::accepts))
        assertEquals(listOf("audio"), kinds.filter(BrowserFileFilter.AUDIO::accepts))
        assertEquals(listOf("file"), kinds.filter(BrowserFileFilter.FILE::accepts))
        assertTrue(BrowserFileFilter.ALL.accepts("future-format"))
    }
}
