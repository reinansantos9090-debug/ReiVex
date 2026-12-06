package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.StandardCharsets

class DetectedLinkExportTest {
    private fun candidate(url: String, format: String = "mp4", quality: String = "720p") =
        DetectedLinkExportCandidate(url, format, quality)

    @Test fun exportsOnlyExplicitSelectionInDeterministicOrder() {
        val candidates = listOf(candidate("https://b.example/video"), candidate("https://a.example/video"))
        val preview = DetectedLinkExport.preview(candidates, setOf(0))
        assertEquals(listOf("https://b.example/video"), preview.items.map { it.url })
        assertEquals("https://b.example/video\n", DetectedLinkExport.txt(preview))
        assertEquals(0, preview.excludedCount)
        val both = DetectedLinkExport.preview(candidates, setOf(0, 1))
        assertEquals(listOf("https://a.example/video", "https://b.example/video"), both.items.map { it.url })
    }

    @Test fun rejectsCredentialedAmbiguousOrNonHttpsUrlsAndCountsThem() {
        val urls = listOf("https://good.example/x", "https://u:p@example.com/x", "https://x.example/a?token=t",
            "https://x.example/a#part", "http://x.example/a", "javascript:alert(1)")
        val preview = DetectedLinkExport.preview(urls.map(::candidate), urls.indices.toSet())
        assertEquals(listOf("https://good.example/x"), preview.items.map { it.url })
        assertEquals(5, preview.excludedCount)
    }

    @Test fun csvEscapesQuotesAndCommasAndNeutralizesFormulaMetadata() {
        val preview = DetectedLinkExport.preview(
            listOf(candidate("https://x.example/a", "=SUM(1,2)", "a\"b")), setOf(0))
        assertEquals("url,format,quality\r\nhttps://x.example/a,\"'=SUM(1,2)\",\"a\"\"b\"\r\n", DetectedLinkExport.csv(preview))
    }

    @Test fun capsInputAndOutputsUtf8Bytes() {
        val candidates = (0..DetectedLinkExport.MAX_CANDIDATES).map { candidate("https://x.example/$it") }
        val preview = DetectedLinkExport.preview(candidates, candidates.indices.toSet())
        assertEquals(DetectedLinkExport.MAX_CANDIDATES, preview.items.size)
        assertEquals(1, preview.excludedCount)
        assertEquals(DetectedLinkExport.txt(preview), String(DetectedLinkExport.txtUtf8(preview), StandardCharsets.UTF_8))
        assertEquals(DetectedLinkExport.csv(preview), String(DetectedLinkExport.csvUtf8(preview), StandardCharsets.UTF_8))
    }

    @Test fun rejectsKnownAuthenticationWithoutCopyingHeaderValues() {
        assertFalse(DetectedLinkExport.canExport(candidate("https://example.com/files/media").copy(observedCredential = true)))
        assertFalse(DetectedLinkExport.canExport(candidate("https://example.com/%74oken/abc/file.mp4")))
        assertTrue(DetectedLinkExport.canExport(candidate("https://example.com/files/cafe.mp4")))
    }

    @Test fun duplicateValidUrlsAreEmittedOnceAndHeadersOrOtherMetadataCannotEnter() {
        val preview = DetectedLinkExport.preview(listOf(
            candidate("https://x.example/a"), candidate("https://x.example/a")
        ), setOf(0, 1))
        assertEquals(1, preview.items.size)
        assertEquals(1, preview.excludedCount)
        assertFalse(DetectedLinkExport.csv(preview).contains("Cookie"))
        assertFalse(DetectedLinkExport.csv(preview).contains("Authorization"))
    }
}
