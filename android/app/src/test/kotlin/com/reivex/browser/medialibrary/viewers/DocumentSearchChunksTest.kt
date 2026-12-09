package com.reivex.browser.medialibrary.viewers

import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentSearchChunksTest {
    @Test fun findsTermsThatCrossDisplayBoundaries() {
        assertEquals(listOf("prefix ABcd"), documentSearchChunks("prefix ABcd suffix", "abcd", 9))
    }

    @Test fun preservesOrderAndIgnoresCase() {
        assertEquals(listOf("x key", "y key"), documentSearchChunks("x keyy keyother", "KEY", 5))
        assertEquals(listOf("abc", "def"), documentSearchChunks("abcdef", "", 3))
        assertEquals(emptyList<String>(), documentSearchChunks("abcdef", "xyz", 3))
    }
}
