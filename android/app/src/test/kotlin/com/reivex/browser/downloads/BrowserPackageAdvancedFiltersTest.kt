package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserPackageAdvancedFiltersTest {
    private val page = "https://source.example/page"
    private val unit = BrowserPackageAdvancedFilters.SizeUnit.MB
    private val detected = BrowserPackageAdvancedFilters.Order.DETECTED
    private fun candidate(name: String, host: String = "files.example.org", bytes: Long? = null) =
        BrowserMediaPackagePolicy.Candidate("https://$host/$name", page, "file", bytes)
    private fun filters(extension: String = "", domain: String = "", subdomains: Boolean = false,
        minimum: String = "", maximum: String = "", sizeUnit: BrowserPackageAdvancedFilters.SizeUnit = unit) =
        BrowserPackageAdvancedFilters.parse(extension, domain, subdomains, minimum, maximum, sizeUnit)
    private fun names(candidate: BrowserMediaPackagePolicy.Candidate): String =
        candidate.url.substringBefore('?').substringAfterLast('/')

    @Test fun exactDomainAndOptionalSubdomainsNeverUseSuffixWithoutBoundary() {
        val root = candidate("a.pdf", "example.org")
        val child = candidate("b.pdf", "cdn.example.org")
        val unrelated = candidate("c.pdf", "evil-example.org")
        val spoof = candidate("d.pdf", "example.org.attacker.test")
        val values = listOf(root, child, unrelated, spoof)
        assertEquals(listOf(root), BrowserPackageAdvancedFilters.visible(values, filters(domain = "EXAMPLE.ORG."), detected, ::names))
        assertEquals(listOf(root, child), BrowserPackageAdvancedFilters.visible(values,
            filters(domain = "example.org", subdomains = true), detected, ::names))
        assertNotNull(filters(domain = "https://example.org").error)
        assertNotNull(filters(domain = "example.org:443").error)
        assertNotNull(filters(domain = "*.example.org").error)
    }

    @Test fun extensionTokensAreLiteralAndDoNotTreatTheQueryAsAnExtension() {
        val pdf = candidate("manual.PDF?signature=1")
        val apk = candidate("app.apk")
        val opaque = candidate("resource?name=file.pdf")
        val f = filters(extension = ".pdf, APK;pdf")
        assertNull(f.error)
        assertEquals(setOf("pdf", "apk"), f.extensions)
        assertEquals(listOf(pdf, apk), BrowserPackageAdvancedFilters.visible(listOf(pdf, apk, opaque), f, detected, ::names))
        assertNotNull(filters(extension = ".*").error)
    }

    @Test fun rangesAreInclusiveDecimalSafeAndNeverGuessUnknownSizes() {
        val lower = candidate("low.zip", bytes = 1_500_000)
        val upper = candidate("high.zip", bytes = 2_000_000)
        val unknown = candidate("unknown.zip")
        val tooSmall = candidate("small.zip", bytes = 1_499_999)
        val f = filters(minimum = "1,5", maximum = "2")
        assertNull(f.error)
        assertEquals(1_500_000L, f.minimumBytes)
        assertEquals(listOf(lower, upper), BrowserPackageAdvancedFilters.visible(listOf(lower, upper, unknown, tooSmall), f, detected, ::names))
        assertEquals(listOf(unknown), BrowserPackageAdvancedFilters.visible(listOf(unknown), filters(), detected, ::names))
        assertNotNull(filters(minimum = "3", maximum = "2").error)
        assertNotNull(filters(minimum = "-1").error)
        assertNotNull(filters(minimum = "0.000000001").error)
        assertNotNull(filters(maximum = "9223372036854775807").error)
        assertEquals(1_000L, filters(minimum = "1", sizeUnit = BrowserPackageAdvancedFilters.SizeUnit.KB).minimumBytes)
        assertEquals(1_000_000_000L, filters(minimum = "1", sizeUnit = BrowserPackageAdvancedFilters.SizeUnit.GB).minimumBytes)
    }

    @Test fun sortingKeepsEqualItemsStableAndUnknownSizeLastBothDirections() {
        val first = candidate("first", bytes = 10)
        val same = candidate("same", bytes = 10)
        val large = candidate("large", bytes = 20)
        val unknown = candidate("unknown")
        val items = listOf(unknown, first, large, same)
        assertEquals(listOf(first, same, large, unknown), BrowserPackageAdvancedFilters.visible(items, filters(),
            BrowserPackageAdvancedFilters.Order.SIZE_ASCENDING, ::names))
        assertEquals(listOf(large, first, same, unknown), BrowserPackageAdvancedFilters.visible(items, filters(),
            BrowserPackageAdvancedFilters.Order.SIZE_DESCENDING, ::names))
        assertEquals(items, BrowserPackageAdvancedFilters.visible(items, filters(), detected, ::names))
    }

    @Test fun filteringDoesNotMutateSelectionsAndInvalidFilterNeverMatchesEverything() {
        val a = candidate("a.pdf")
        val b = candidate("b.zip")
        val selected = setOf(a.url, b.url)
        val visible = BrowserPackageAdvancedFilters.visible(listOf(a, b), filters(extension = "pdf"), detected, ::names)
        assertEquals(setOf(b.url), BrowserMediaPackagePolicy.invertVisible(selected, visible))
        assertEquals(setOf(a.url, b.url), selected)
        assertTrue(BrowserPackageAdvancedFilters.visible(listOf(a, b), filters(minimum = "bad"), detected, ::names).isEmpty())
    }

    @Test fun filtersRemainLinearAndStableAcrossLargeReviewedLists() {
        val values = List(10_000) { candidate("$it.pdf", bytes = it.toLong()) }
        val visible = BrowserPackageAdvancedFilters.visible(values,
            filters(minimum = "5", maximum = "6", sizeUnit = BrowserPackageAdvancedFilters.SizeUnit.KB), detected, ::names)
        assertEquals(1001, visible.size)
        assertEquals(values[5000], visible.first())
        assertEquals(values[6000], visible.last())
    }

    @Test fun mimeAndDurationFiltersOnlyUseObservedEvidence() {
        val filters = BrowserPackageAdvancedFilters.parse("", "", false, "", "",
            BrowserPackageAdvancedFilters.SizeUnit.MB, "video/*", "2,5", "9")
        val row = BrowserMediaPackagePolicy.Candidate("https://cdn.example/clip", "https://example.org/p",
            "video", mime = "video/mp4;charset=utf-8", durationSeconds = 8.0)
        assertTrue(filters.accepts(row, null))
        assertFalse(filters.accepts(row.copy(mime = null), null))
        assertFalse(filters.accepts(row.copy(durationSeconds = Double.NaN), null))
        assertFalse(filters.accepts(row.copy(durationSeconds = 10.0), null))
    }

    @Test fun packageTotalsSeparateEstimatesFromConfirmedSizes() {
        val base = BrowserMediaPackagePolicy.Candidate("https://cdn.example/clip", "https://example.org/p", "video")
        val summary = BrowserMediaPackagePolicy.summary(listOf(base.copy(knownBytes = 100),
            base.copy(knownBytes = 1_000, sizeEstimated = true), base))
        assertEquals(java.math.BigInteger.valueOf(100), summary.knownBytes)
        assertEquals(java.math.BigInteger.valueOf(1_000), summary.estimatedBytes)
        assertEquals(1, summary.estimatedSizes)
        assertEquals(1, summary.unknownSizes)
    }
}
