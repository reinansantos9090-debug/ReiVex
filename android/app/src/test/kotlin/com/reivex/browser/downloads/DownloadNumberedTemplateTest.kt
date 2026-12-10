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
    @Test fun combinesIndependentLetterAndNumberRangesInPathOrder() {
        val result = DownloadNumberedTemplate.generate(
            "https://example.com/{n2}/episode-{n1}-{n2}.zip",
            mapOf("n1" to DownloadTemplateRange("3", "5", "2", "3"),
                "n2" to DownloadTemplateRange("A", "E", "2")),
        ) as NumberedDownloadResult.Ready
        assertEquals(
            listOf("A/episode-003-A", "A/episode-005-A", "C/episode-003-C", "C/episode-005-C",
                "E/episode-003-E", "E/episode-005-E").map { "https://example.com/$it.zip" },
            result.review.links.map { it.url },
        )
    }

    @Test fun acceptsLowercaseLettersAndKeepsLegacyMarkerAvailable() {
        val result = DownloadNumberedTemplate.generate(
            "https://example.com/{n}/{n1}.pdf",
            mapOf("n" to DownloadTemplateRange("007", "7", "1", "3"),
                "n1" to DownloadTemplateRange("x", "z", "2")),
        ) as NumberedDownloadResult.Ready
        assertEquals(listOf("https://example.com/007/x.pdf", "https://example.com/007/z.pdf"),
            result.review.links.map { it.url })
    }

    @Test fun rejectsLargeProductMissingMarkersAndMalformedRangesBeforeGeneration() {
        val url = "https://example.com/{n1}/{n2}"
        val letters = DownloadTemplateRange("a", "z", "1")
        val number = DownloadTemplateRange("1", "2", "1")
        fun evaluate(ranges: Map<String, DownloadTemplateRange>, template: String = url) =
            DownloadNumberedTemplate.generate(template, ranges) is NumberedDownloadResult.Invalid
        assertTrue(evaluate(mapOf("n1" to letters, "n2" to number)))
        assertTrue(evaluate(mapOf("n1" to number)))
        assertTrue(evaluate(mapOf("n1" to number, "n2" to number, "n3" to number)))
        assertTrue(evaluate(mapOf("n1" to DownloadTemplateRange("a", "Z", "1"), "n2" to number)))
        assertTrue(evaluate(mapOf("n1" to DownloadTemplateRange("a", "b", "1", "2"), "n2" to number)))
        assertTrue(evaluate(mapOf("n1" to DownloadTemplateRange("z", "a", "1"), "n2" to number)))
        assertTrue(evaluate(mapOf("n1" to number, "n2" to number), "https://{n1}.example.com/{n2}"))
    }
}
