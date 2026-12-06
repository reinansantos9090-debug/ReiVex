package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPackageVideoDeclarationsTest {
    private fun candidate(
        format: String = "hls", fps: Int? = 29_970, codecIds: List<String> = listOf("avc1.640028", "mp4a.40.2"),
    ) = BrowserMediaPackagePolicy.Candidate(
        url = "https://example.com/variant.m3u8", page = "https://example.com/watch", format = format,
        hlsVariantMetadata = BrowserHlsVariantMetadata.Hints(fps, codecIds),
    )

    @Test fun undecoratedReviewRetainsRowsWithNoEvidence() {
        val empty = BrowserPackageVideoDeclarations.parse("", "", "")
        val unknown = candidate(fps = null, codecIds = emptyList())
        assertFalse(empty.active)
        assertTrue(empty.accepts(unknown))
        assertFalse(BrowserPackageVideoDeclarations.parse("24", "", "").accepts(unknown))
        assertFalse(BrowserPackageVideoDeclarations.parse("", "", "avc1").accepts(unknown))
    }

    @Test fun filtersDeclaredMaximumAtExactMilliFpsAndDoesNotAssumeConstantFrameRate() {
        assertTrue(BrowserPackageVideoDeclarations.parse("29,970", "29.970", "").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("29.971", "", "").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("", "29.969", "").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("24", "", "").accepts(candidate(format = "file")))
    }

    @Test fun codecUsesExactIdOrWholeFamilyAndNeverGuessesFromFileExtension() {
        assertTrue(BrowserPackageVideoDeclarations.parse("", "", " AVC1 ").accepts(candidate()))
        assertTrue(BrowserPackageVideoDeclarations.parse("", "", "mp4a.40.2").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("", "", "avc").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("", "", "avc1.640029").accepts(candidate()))
        assertFalse(BrowserPackageVideoDeclarations.parse("", "", "avc1").accepts(candidate(format = "dash")))
    }

    @Test fun invalidInputFailsClosedAndReportsAnError() {
        listOf(
            Triple("24e1", "", ""), Triple("0.0001", "", ""), Triple("30", "24", ""),
            Triple("", "1000.001", ""), Triple("", "", "avc1*"), Triple("", "", "avc1..test"),
            Triple("", "", "a".repeat(80)),
        ).forEach { (minimum, maximum, codec) ->
            val filter = BrowserPackageVideoDeclarations.parse(minimum, maximum, codec)
            assertNotNull(filter.error)
            assertFalse(filter.accepts(candidate()))
        }
        assertNull(BrowserPackageVideoDeclarations.parse("0", "1000", "avc1").error)
    }
}
