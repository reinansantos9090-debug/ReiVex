package com.reivex.browser.medialibrary.video.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalSubtitleResolverTest {
    @Test
    fun knownSidecarFormatsKeepTheirOriginalMimeTypes() {
        assertEquals("application/x-subrip", LocalSubtitleResolver.mimeForExtension("srt"))
        assertEquals("text/x-ssa", LocalSubtitleResolver.mimeForExtension("ssa"))
        assertEquals("text/x-ssa", LocalSubtitleResolver.mimeForExtension("ass"))
        assertEquals("text/vtt", LocalSubtitleResolver.mimeForExtension("vtt"))
        assertEquals("application/pgs", LocalSubtitleResolver.mimeForExtension("SUP"))
    }

    @Test
    fun unsupportedSidecarFormatsAreIgnored() {
        assertNull(LocalSubtitleResolver.mimeForExtension("txt"))
        assertNull(LocalSubtitleResolver.mimeForExtension("scc"))
    }
}
