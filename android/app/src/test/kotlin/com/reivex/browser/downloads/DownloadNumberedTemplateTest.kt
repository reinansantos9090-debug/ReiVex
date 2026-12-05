package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadNumberedTemplateTest {
    private val path = "https://example.com/archive-{n}.zip"
    private fun generate(url: String = path, start: String = "1", end: String = "6", step: String = "1", width: String = "") =
        DownloadNumberedTemplate.generate(url, start, end, step, width)

    @Test fun createsOrderedPaddedLinksInExistingReview() {
        val result = generate(step = "2", width = "3") as NumberedDownloadResult.Ready
        val expected = listOf("001", "003", "005").map { "https://example.com/archive-$it.zip" }
        assertEquals(expected, result.review.links.map { it.url })
        assertEquals(expected.joinToString("\n"), result.text)
        assertEquals(expected.drop(1), result.review.selectedLinks(setOf(1)).map { it.url })
    }

    @Test fun boundsBatchAndIncludesEndpointWhenAligned() {
        val exactly = generate(start = "0", end = "49") as NumberedDownloadResult.Ready
        assertEquals(DOWNLOAD_BATCH_MAX_LINKS, exactly.review.links.size)
        assertEquals("https://example.com/archive-49.zip", exactly.review.links.last().url)
        assertTrue(generate(start = "0", end = "50") is NumberedDownloadResult.Invalid)
        assertTrue(generate(start = "0", end = "999999999") is NumberedDownloadResult.Invalid)
    }

    @Test fun rejectsNonPathOrRepeatedPlaceholderAndCredentialedVariants() {
        listOf("http://example.com/{n}", "https://{n}.example.com/a", "https://example.com/a?q={n}",
            "https://example.com/a/{n}?private=1", "https://example.com/a/{n}#preview",
            "https://user:secret@example.com/a/{n}", "https://example.com/{n}/{n}",
            "https://example.com/a/%7Bn%7D", "https://example.com:65536/{n}",
            "https://example.com/\n/{n}", "https://example.com/{n}/{other}").forEach {
            assertTrue(it, generate(url = it) is NumberedDownloadResult.Invalid)
        }
    }

    @Test fun rejectsOverflowAndInvalidNumberRanges() {
        assertTrue(generate(start = "-1") is NumberedDownloadResult.Invalid)
        assertTrue(generate(start = "10", end = "2") is NumberedDownloadResult.Invalid)
        assertTrue(generate(end = "9999999999999999999") is NumberedDownloadResult.Invalid)
        assertTrue(generate(step = "0") is NumberedDownloadResult.Invalid)
        assertTrue(generate(width = "10") is NumberedDownloadResult.Invalid)
        val limits = generate(start = "999999998", end = "999999999", step = "999999999") as NumberedDownloadResult.Ready
        assertEquals(1, limits.review.links.size)
    }

    @Test fun overlongExpandedBatchNeverReturnsAPartialList() {
        val url = "https://example.com/${"a".repeat(2000)}{n}.zip"
        assertTrue(generate(url = url, start = "1", end = "50") is NumberedDownloadResult.Invalid)
    }
}
