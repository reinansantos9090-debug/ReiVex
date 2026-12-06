package com.reivex.browser.downloads

import com.reivex.browser.downloads.BrowserCaptureSourceEvidence.Source
import org.junit.Assert.*
import org.junit.Test

class BrowserPackageAdvancedFiltersTest {
    private val page = "https://source.example/page"
    private val unit = BrowserPackageAdvancedFilters.SizeUnit.MB
    private val detected = BrowserPackageAdvancedFilters.Order.DETECTED
    private fun candidate(name: String, host: String = "files.example.org", bytes: Long? = null) =
        BrowserMediaPackagePolicy.Candidate("https://$host/$name", page, "file", bytes)
    private fun filters(extension: String = "", domain: String = "", subdomains: Boolean = false,
        minimum: String = "", maximum: String = "", sizeUnit: BrowserPackageAdvancedFilters.SizeUnit = unit,
        source: Source? = null) =
        BrowserPackageAdvancedFilters.parse(extension, domain, subdomains, minimum, maximum, sizeUnit, source = source)
    private fun names(candidate: BrowserMediaPackagePolicy.Candidate): String =
        candidate.url.substringBefore('?').substringAfterLast('/')

    @Test fun durationOrderingKeepsUnknownsAndInvalidEvidenceLastWithoutUnstableTies() {
        val absent = candidate("absent.mp4")
        val longest = candidate("long.mp4").copy(durationSeconds = 904.0)
        val short = candidate("short.mp4").copy(durationSeconds = 7.0)
        val tie = candidate("tie.mp4").copy(durationSeconds = 7.0)
        val nan = candidate("nan.mp4").copy(durationSeconds = Double.NaN)
        val infinity = candidate("infinity.mp4").copy(durationSeconds = Double.POSITIVE_INFINITY)
        val zero = candidate("zero.mp4").copy(durationSeconds = 0.0)
        val input = listOf(absent, short, longest, nan, tie, infinity, zero)
        val unknown = listOf(absent, nan, infinity, zero)
        fun sorted(order: BrowserPackageAdvancedFilters.Order) =
            BrowserPackageAdvancedFilters.visible(input, filters(), order) { error("Do not resolve filenames for duration") }
        assertEquals(listOf(longest, short, tie) + unknown, sorted(BrowserPackageAdvancedFilters.Order.LONGEST))
        assertEquals(listOf(short, tie, longest) + unknown, sorted(BrowserPackageAdvancedFilters.Order.SHORTEST))
        assertEquals(input, sorted(detected))
    }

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

    @Test fun recentOrderIsStableAndPutsUntimedRowsAfterSignedNativeReceipts() {
        fun observed(name: String, time: Long?) = candidate(name).copy(
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("download-link", time),
        )
        val missing = candidate("missing")
        val first = observed("first", 20)
        val negative = observed("negative", -30)
        val derived = candidate("derived").copy(
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("master", Long.MAX_VALUE),
        )
        val same = observed("same", 20)
        val zero = observed("zero", 0)
        val oldest = observed("oldest", Long.MIN_VALUE)
        val newest = observed("newest", Long.MAX_VALUE)
        val untimed = observed("untimed", null)
        val inputs = listOf(missing, first, negative, derived, same, zero, oldest, newest, untimed)
        assertEquals(listOf(newest, first, same, zero, negative, oldest, missing, derived, untimed),
            BrowserPackageAdvancedFilters.visible(inputs, filters(), BrowserPackageAdvancedFilters.Order.RECENT) {
                error("Recency does not require a name")
            })
        assertEquals(inputs, BrowserPackageAdvancedFilters.visible(inputs, filters(), detected) {
            error("List order does not require a name")
        })
    }

    @Test fun sourceFilterIncludesBothUnknownFormsWithoutResolvingNames() {
        val absent = candidate("absent")
        val unknown = candidate("unknown").copy(
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("not-an-origin", 15),
        )
        val reported = candidate("reported").copy(
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("response-file", 25),
        )
        val untimedLink = candidate("untimed-link").copy(
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture(null, null, validatedPagedLink = true),
        )
        val inputs = listOf(absent, reported, unknown, untimedLink)
        assertTrue(filters(source = Source.UNKNOWN).active)
        assertEquals(Source.UNKNOWN, BrowserPackageAdvancedFilters.captureSource(absent))
        assertEquals(Source.UNKNOWN, BrowserPackageAdvancedFilters.captureSource(unknown))
        assertEquals(listOf(absent, unknown),
            BrowserPackageAdvancedFilters.visible(inputs, filters(source = Source.UNKNOWN), detected) {
                error("Origin does not require a name")
            })
        assertEquals(listOf(untimedLink),
            BrowserPackageAdvancedFilters.visible(inputs, filters(source = Source.PAGE_LINK), detected) {
                error("Origin does not require a name")
            })
        assertEquals(listOf(reported), BrowserPackageAdvancedFilters.visible(inputs,
            filters(source = Source.PAGE_REPORTED_RESPONSE), BrowserPackageAdvancedFilters.Order.RECENT) {
            error("Origin and recency do not require a name")
        })
    }

    @Test fun sourceComposesWithExistingFiltersBeforeResolvingExtensionAndPreservesSelection() {
        val report = BrowserCaptureSourceEvidence.fromCapture("response-file", 40)
        val pdf = candidate("file.pdf", bytes = 2_000_000).copy(
            mime = "application/pdf", captureEvidence = report,
        )
        val wrongSource = pdf.copy(
            url = "https://files.example.org/no-report.pdf",
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("download-link", 99),
        )
        val wrongDomain = pdf.copy(url = "https://elsewhere.example.org/file.pdf")
        val wrongSize = pdf.copy(url = "https://files.example.org/small.pdf", knownBytes = 500_000)
        val wrongMime = pdf.copy(url = "https://files.example.org/wrong-mime.pdf", mime = "application/zip")
        val wrongExtension = pdf.copy(url = "https://files.example.org/file.bin")
        val inputs = listOf(wrongSource, wrongDomain, wrongSize, wrongMime, wrongExtension, pdf)
        val selection = setOf(pdf.url, wrongSource.url)
        val review = BrowserMediaPackagePolicy.Review(page, inputs, skipped = 0)
        val loadedNames = mutableListOf<String>()
        val visible = BrowserPackageAdvancedFilters.visible(
            inputs,
            filters(extension = ".pdf", domain = "files.example.org", minimum = "1",
                source = Source.PAGE_REPORTED_RESPONSE).copy(mime = "application/pdf"),
            BrowserPackageAdvancedFilters.Order.RECENT,
        ) {
            loadedNames += it.url
            names(it)
        }
        assertEquals(listOf(pdf), visible)
        assertEquals(listOf(wrongExtension.url, pdf.url), loadedNames)
        assertEquals(listOf(wrongSource, pdf), BrowserMediaPackagePolicy.selected(review, selection))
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
