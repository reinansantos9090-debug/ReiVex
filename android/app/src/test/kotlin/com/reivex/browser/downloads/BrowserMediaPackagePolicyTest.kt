package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserMediaPackagePolicyTest {
    private val page = "https://example.test/watch"

    private fun candidate(
        url: String = "https://cdn.test/video.mp4",
        pageUrl: String = page,
        format: String = "video",
        bytes: Long? = 100L,
        credential: Boolean = false,
        targetAllowed: Boolean = true,
    ) = BrowserMediaPackagePolicy.Candidate(url, pageUrl, format, bytes, credential, targetAllowed)

    @Test fun selectedOnlyIsAnOrderedProjectionNotAConfirmationFilter() {
        val first = candidate(url = "https://cdn.test/first.mp4")
        val second = candidate(url = "https://edge.test/second.mp4")
        val hidden = candidate(url = "https://edge.test/file.pdf", format = "file")
        val unselected = candidate(url = "https://cdn.test/unselected.mp4")
        val review = checkNotNull(BrowserMediaPackagePolicy.review(
            listOf(first, second, hidden, unselected), page, eligible = true,
        ))
        val selected = setOf(first.url, hidden.url, second.url)
        val filteredAndSorted = listOf(second, unselected, first)
        val projection = BrowserMediaPackagePolicy.selectedProjection(filteredAndSorted, selected)
        assertEquals(listOf(second, first), projection)
        assertEquals(listOf(listOf(second), listOf(first)),
            BrowserPackageDomainGrouping.group(projection).map { it.candidates })
        assertEquals(listOf(first, second, hidden), BrowserMediaPackagePolicy.selected(review, selected))
        assertTrue(BrowserMediaPackagePolicy.selectedProjection(filteredAndSorted, emptySet()).isEmpty())
        assertTrue(BrowserMediaPackagePolicy.selectedProjection(filteredAndSorted, setOf(hidden.url)).isEmpty())
        assertEquals(listOf(second), BrowserMediaPackagePolicy.selectedProjection(filteredAndSorted, selected - first.url))
    }

    @Test fun morePagesDoNotReplacePreviouslyReviewedItemsOrAutoSelectNewOnes() {
        val page = "https://example.test/files"
        val first = BrowserMediaPackagePolicy.Candidate("https://example.test/first.pdf#old", page, "file", 20L,
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture("response-file", 42L))
        val second = BrowserMediaPackagePolicy.Candidate("https://example.test/second.zip", page, "file",
            captureEvidence = BrowserCaptureSourceEvidence.fromCapture(null, null, validatedPagedLink = true))
        val initial = checkNotNull(BrowserMediaPackagePolicy.review(listOf(first), page, eligible = true))
        val expanded = BrowserMediaPackagePolicy.appendReviewed(
            initial, listOf(first.copy(url = "https://example.test/first.pdf#new"), second),
        )
        assertEquals(listOf(first, second), expanded.candidates)
        assertEquals(1, expanded.skipped)
        assertEquals(42L, expanded.candidates.first().captureEvidence?.receivedAt)
        assertEquals(BrowserCaptureSourceEvidence.Source.PAGE_LINK, expanded.candidates.last().captureEvidence?.source)
        assertNull(expanded.candidates.last().captureEvidence?.receivedAt)
        assertEquals(listOf(first), BrowserMediaPackagePolicy.selected(expanded, setOf(first.url)))
        assertEquals(listOf(first),
            BrowserMediaPackagePolicy.selectedProjection(expanded.candidates, setOf(first.url)))
    }

    @Test fun localRereadReplacesTheDraftWithoutCarryingGoneSelectionsOrChangingSignedLinks() {
        val old = candidate(url = "https://cdn.test/old.pdf", format = "file")
        val previous = checkNotNull(BrowserMediaPackagePolicy.review(listOf(old), page, eligible = true))
        val signed = candidate(url = "https://cdn.test/file.pdf?sig=first", format = "file")
        val other = signed.copy(url = "https://cdn.test/file.pdf?sig=second")
        val next = BrowserMediaPackagePolicy.replaceWithLocalRead(previous, listOf(
            signed, signed.copy(url = signed.url + "#section"), other,
            candidate(url = "https://cdn.test/wrong.pdf", pageUrl = "https://other.test/files"),
            candidate(url = "https://cdn.test/restricted.pdf", credential = true),
        ), finished = false)
        assertEquals(listOf(old), previous.candidates)
        assertEquals(listOf(signed, other), next.candidates)
        assertEquals(3, next.skipped)
        assertTrue(next.candidatesMayBeTruncated)
        assertNull(BrowserMediaPackagePolicy.selected(next, setOf(old.url)))
        assertTrue(BrowserMediaPackagePolicy.selectedProjection(next.candidates, setOf(old.url)).isEmpty())
        assertNull(BrowserMediaPackagePolicy.selected(next, emptySet()))
        val emptyAfterCompleteReread = BrowserMediaPackagePolicy.replaceWithLocalRead(next, emptyList(), finished = true)
        assertTrue(emptyAfterCompleteReread.candidates.isEmpty())
        assertFalse(emptyAfterCompleteReread.candidatesMayBeTruncated)
    }

    @Test fun shelfFallbackCannotDonateAnAttachmentNameFromAnotherPage() {
        val url = "https://cdn.test/opaque?sig=retained"
        val old = BrowserMediaOption(url, "https://example.test/old", "frame", "", "file",
            "attachment", mimeHint = "application/pdf", receivedAt = 100L,
            disposition = "attachment; filename=old-report.pdf")
        val current = old.copy(page = page, origin = "response-file", receivedAt = 110L, disposition = "")
        val shelf = BrowserMediaShelf()
        shelf.record(old)
        shelf.record(current)
        val snapshot = shelf.available(120L)
        assertEquals(page, snapshot.single().page)
        val evidence = BrowserMediaPackagePolicy.capturedNames(page, snapshot).getValue(url)
        assertNull(evidence.disposition)
        assertEquals("application/pdf", evidence.mime)
    }

    @Test fun reviewKeepsSupportedSamePageCandidatesAndDeduplicatesExactUrls() {
        val review = BrowserMediaPackagePolicy.review(listOf(
            candidate(),
            candidate(url = "https://cdn.test/video.mp4#section"),
            candidate(url = "https://cdn.test/audio.m4a", format = "audio"),
            candidate(url = "https://cdn.test/video.mp4?token=other"),
            candidate(url = "https://cdn.test/elsewhere.mp4", pageUrl = "https://other.test/watch"),
            candidate(url = "https://cdn.test/secret.mp4", credential = true),
            candidate(url = "https://cdn.test/huge.mp4", bytes = Long.MAX_VALUE),
            candidate(url = "https://cdn.test/landing", targetAllowed = false),
        ), page, eligible = true)

        assertNotNull(review)
        assertEquals(listOf("https://cdn.test/video.mp4", "https://cdn.test/audio.m4a",
            "https://cdn.test/video.mp4?token=other", "https://cdn.test/huge.mp4"),
            review!!.candidates.map { it.url })
        assertEquals(4, review.skipped)
    }

    private fun fileOption(
        url: String,
        header: String = "",
        mimeHint: String = "",
        pageUrl: String = page,
        receipt: Long = 10L,
        origin: String = "attachment",
    ) = BrowserMediaOption(url, pageUrl, "frame", "", "file", origin,
        mimeHint = mimeHint, receivedAt = receipt, disposition = header)

    private fun namedCandidate(option: BrowserMediaOption): BrowserMediaPackagePolicy.Candidate =
        candidate(url = option.url, pageUrl = option.page, format = "file").copy(
            namingEvidence = BrowserMediaPackagePolicy.capturedNames(page, listOf(option))[option.url],
        )

    @Test fun attachmentFilenameControlsPackageDisplayEnqueueAndFilters() {
        val row = namedCandidate(fileOption(
            "https://cdn.test/object?sig=a%2Bb",
            "attachment; filename=download.bin; filename*=UTF-8'pt'Manual%20de%20instala%C3%A7%C3%A3o.pdf",
            "application/octet-stream",
        ))
        assertEquals("Manual de instalação.pdf", BrowserMediaPackagePolicy.fileName(row))
        assertEquals("Manual de instalação.pdf", BrowserMediaPackagePolicy.enqueueFileName(row))
        assertEquals(listOf(row), BrowserMediaPackagePolicy.visible(
            listOf(row), BrowserMediaPackagePolicy.Filter.FILE, "instalação",
        ))
        val filter = BrowserPackageAdvancedFilters.parse(
            "pdf", "", false, "", "", BrowserPackageAdvancedFilters.SizeUnit.MB,
        )
        assertEquals(listOf(row), BrowserPackageAdvancedFilters.visible(
            listOf(row), filter, BrowserPackageAdvancedFilters.Order.DETECTED, BrowserMediaPackagePolicy::fileName,
        ))
    }

    @Test fun anExplicitFilenameSurvivesGenericBadOrConflictingTypeEvidence() {
        val apk = fileOption(
            "https://cdn.test/ReiVex-demo.apk?sig=exact",
            "attachment; filename=download.bin",
            "application/pdf",
        )
        assertEquals("ReiVex-demo.apk", BrowserMediaPackagePolicy.fileName(namedCandidate(apk)))
        val wrongHeaders = listOf(
            "attachment; filename*=UNSUPPORTED''not-the-app.pdf",
            "inline; filename=not-the-app.pdf",
            "attachment; filename=not-the-app.pdf\r\nX-Unrelated: injected",
        )
        wrongHeaders.forEach { header ->
            assertEquals(header, "ReiVex-demo.apk", BrowserMediaPackagePolicy.enqueueFileName(
                namedCandidate(apk.copy(disposition = header)),
            ))
        }
        val unobserved = apk.copy(disposition = "attachment; filename=not-the-app.pdf", origin = "download-link")
        assertEquals("ReiVex-demo.apk", BrowserMediaPackagePolicy.fileName(namedCandidate(unobserved)))
    }

    @Test fun opaqueUrlsUseOnlyRecognizedMimeAndNoNameHasNeutralFallback() {
        val opaque = fileOption("https://cdn.test/object?proof=exact")
        val declared = namedCandidate(opaque.copy(mimeHint = "application/pdf; charset=utf-8"))
        assertEquals("download.pdf", BrowserMediaPackagePolicy.fileName(declared))
        val docx = namedCandidate(opaque.copy(
            mimeHint = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ))
        assertEquals("download.docx", BrowserMediaPackagePolicy.fileName(docx))
        for (noType in listOf("", "application/octet-stream", "binary/octet-stream", "application/zip\n")) {
            val unknown = namedCandidate(opaque.copy(mimeHint = noType))
            assertNull(BrowserMediaPackagePolicy.fileName(unknown))
            assertEquals("download", BrowserMediaPackagePolicy.enqueueFileName(unknown))
        }
        val signed = namedCandidate(fileOption(
            "https://cdn.test/object?response-content-disposition=attachment%3B+filename%3DReport.pdf",
            mimeHint = "application/octet-stream",
        ))
        assertEquals("Report.pdf", BrowserMediaPackagePolicy.fileName(signed))
    }

    @Test fun observedNamesCannotCrossPageOrSignedResourceBoundaries() {
        val expected = fileOption(
            "https://cdn.test/object?sig=first", "attachment; filename=SamePage.pdf", "application/pdf",
        )
        val foreign = expected.copy(
            page = "https://example.test/elsewhere",
            disposition = "attachment; filename=OtherPage.pdf",
            receivedAt = 90L,
        )
        val otherSignature = expected.copy(
            url = "https://cdn.test/object?sig=second",
            disposition = "attachment; filename=OtherSignature.epub",
            mimeHint = "application/epub+zip",
        )
        val hints = BrowserMediaPackagePolicy.capturedNames(page, listOf(foreign, expected, otherSignature))
        assertEquals("SamePage.pdf", BrowserMediaPackagePolicy.fileName(
            candidate(url = expected.url).copy(namingEvidence = hints[expected.url]),
        ))
        assertEquals("OtherSignature.epub", BrowserMediaPackagePolicy.fileName(
            candidate(url = otherSignature.url).copy(namingEvidence = hints[otherSignature.url]),
        ))
        assertFalse(hints.containsKey("https://cdn.test/object?sig=third"))
        assertTrue(BrowserMediaPackagePolicy.capturedNames(page, listOf(foreign)).isEmpty())
    }

    @Test fun reviewRejectsInvalidContextAndRetainsLargeReview() {
        assertNull(BrowserMediaPackagePolicy.review(listOf(candidate()), page, eligible = false))
        assertNull(BrowserMediaPackagePolicy.review(listOf(candidate()), "file:///private", eligible = true))
        val large = BrowserMediaPackagePolicy.review(List(140) { candidate(url = "https://cdn.test/$it.mp4") }, page, true)!!
        assertEquals(140, large.candidates.size)
        assertEquals(0, large.skipped)
        val allUrls = large.candidates.map { it.url }.toSet()
        assertEquals(140, BrowserMediaPackagePolicy.selected(large, allUrls)!!.size)
        assertNull(BrowserMediaPackagePolicy.selected(large, emptySet()))
        val truncated = BrowserMediaPackagePolicy.review(listOf(candidate()), page, true, candidatesMayBeTruncated = true)!!
        assertTrue(truncated.candidatesMayBeTruncated)
        val incompatible = BrowserMediaPackagePolicy.review(listOf(candidate(bytes = 0)), page, true)!!
        assertTrue(incompatible.candidates.isEmpty())
        assertEquals(1, incompatible.skipped)
    }

    @Test fun selectedItemsHaveNoArtificialCountOrAggregateByteCeiling() {
        val review = BrowserMediaPackagePolicy.review(listOf(
            candidate(url = "https://cdn.test/a.mp4", bytes = Long.MAX_VALUE),
            candidate(url = "https://cdn.test/b.mp4", bytes = Long.MAX_VALUE),
            candidate(url = "https://cdn.test/c.mp4", bytes = null),
        ), page, true)!!

        assertNull(BrowserMediaPackagePolicy.selected(review, emptySet()))
        assertNull(BrowserMediaPackagePolicy.selected(review, setOf("https://unknown.test/x.mp4")))
        val selected = BrowserMediaPackagePolicy.selected(review, review.candidates.map { it.url }.toSet())!!
        assertEquals(3, selected.size)
        val summary = BrowserMediaPackagePolicy.summary(selected)
        assertEquals(java.math.BigInteger.valueOf(Long.MAX_VALUE).multiply(java.math.BigInteger.TWO), summary.knownBytes)
        assertEquals(1, summary.unknownSizes)
    }

    @Test fun staleProfileEpochPageLifecycleAndPrivateContextsAreRefused() {
        val review = BrowserMediaPackagePolicy.review(listOf(candidate()), page, true)!!
        fun current(p: String = page, profile: String = "default", expectedProfile: String = "default",
            epoch: Int = 3, expectedEpoch: Int = 3, resumed: Boolean = true, private: Boolean = false) =
            BrowserMediaPackagePolicy.isCurrent(review, p, profile, expectedProfile, epoch, expectedEpoch, resumed, private)

        assertTrue(current())
        assertFalse(current(p = "https://example.test/changed"))
        assertFalse(current(profile = "other"))
        assertFalse(current(expectedProfile = "other"))
        assertFalse(current(epoch = 4))
        assertFalse(current(expectedEpoch = 4))
        assertFalse(current(resumed = false))
        assertFalse(current(private = true))
    }

    private fun rendition(
        url: String, quality: String, master: String = "", format: String = "hls",
        playerConfirmed: Boolean = false, separateAudio: Boolean = false,
    ) = BrowserMediaPackagePolicy.Candidate(
        url, page, format, quality = quality, masterUrl = master,
        playerConfirmed = playerConfirmed, separateAudio = separateAudio,
    )

    @Test fun preselectionKeepsOnlyBestQualityPerVideoAndAllIndependentItems() {
        val master = "https://cdn.test/master.m3u8"
        val high = rendition("https://cdn.test/1080/index.m3u8", "1080p", master)
        val medium = rendition("https://cdn.test/720/index.m3u8", "720p", master)
        val low = rendition("https://cdn.test/480/index.m3u8", "480p", master)
        val document = candidate(url = "https://cdn.test/manual.pdf", format = "file")
        val audio = candidate(url = "https://cdn.test/track.m4a", format = "audio")
        val unknown = rendition("https://cdn.test/stream.m3u8", "Qualidade não informada")
        assertEquals(
            setOf(high.url, document.url, audio.url, unknown.url),
            BrowserMediaPackagePolicy.preselectedUrls(listOf(medium, document, low, audio, unknown, high)),
        )
    }

    @Test fun preselectionKeepsOneSourceWhenTwoMastersDuplicateEveryQuality() {
        val masterA = "https://cdn-a.test/master.m3u8"
        val masterB = "https://cdn-b.test/master.m3u8"
        val a1080 = rendition("https://cdn-a.test/1080/index.m3u8", "1080p", masterA)
        val a720 = rendition("https://cdn-a.test/720/index.m3u8", "720p", masterA)
        val b1080 = rendition("https://cdn-b.test/1080/index.m3u8", "1080p", masterB, playerConfirmed = true)
        val b720 = rendition("https://cdn-b.test/720/index.m3u8", "720p", masterB)
        assertEquals(
            setOf(b1080.url),
            BrowserMediaPackagePolicy.preselectedUrls(listOf(a1080, a720, b720, b1080)),
        )
    }

    @Test fun preselectionDoesNotCollapseDistinctDirectEpisodes() {
        val ep01High = rendition("https://cdn.test/ep01-1080p.mp4", "1080p", format = "video")
        val ep01Low = rendition("https://cdn.test/ep01-720p.mp4", "720p", format = "video")
        val ep02 = rendition("https://cdn.test/ep02-720p.mp4", "720p", format = "video")
        assertEquals(
            setOf(ep01High.url, ep02.url),
            BrowserMediaPackagePolicy.preselectedUrls(listOf(ep01Low, ep02, ep01High)),
        )
    }

    @Test fun iframeCandidatesAreAcceptedOnlyForVouchedSourcePages() {
        val iframePage = "https://player.test/embed/episode-1"
        val fromIframe = candidate(url = "https://cdn.test/1080/index.m3u8", pageUrl = iframePage, format = "hls")
        val foreign = candidate(url = "https://cdn.test/other.mp4", pageUrl = "https://other.test/watch")
        val review = checkNotNull(BrowserMediaPackagePolicy.review(
            listOf(fromIframe, foreign), page, eligible = true, sourcePages = setOf(iframePage),
        ))
        assertEquals(page, review.page)
        assertEquals(listOf(fromIframe), review.candidates)
        assertEquals(1, review.skipped)
        // Without vouching, the previous same-page-only boundary holds.
        val unvouched = checkNotNull(BrowserMediaPackagePolicy.review(
            listOf(fromIframe), page, eligible = true,
        ))
        assertTrue(unvouched.candidates.isEmpty())
        assertEquals(1, unvouched.skipped)
    }

    @Test fun packageNamesCarryQualitySoRenditionsDoNotCollide() {
        val variant = rendition("https://cdn.test/1080/index.m3u8", "1080p", "https://cdn.test/master.m3u8")
        assertEquals("video-1080p", BrowserMediaPackagePolicy.enqueueFileName(variant))
        val direct = rendition("https://cdn.test/episode.mp4", "720p", format = "video")
        assertEquals("episode-720p.mp4", BrowserMediaPackagePolicy.fileName(direct))
        val alreadyLabelled = rendition("https://cdn.test/episode-720p.mp4", "720p", format = "video")
        assertEquals("episode-720p.mp4", BrowserMediaPackagePolicy.fileName(alreadyLabelled))
    }

    @Test fun onlyDownloadNowWithInsertedItemsAndCurrentContextReleasesPackageQueue() {
        assertTrue(BrowserMediaPackagePolicy.shouldReleaseQueue(
            BrowserMediaPackagePolicy.Action.DOWNLOAD_NOW, 1, true,
        ))
        assertFalse(BrowserMediaPackagePolicy.shouldReleaseQueue(
            BrowserMediaPackagePolicy.Action.ADD_TO_QUEUE, 1, true,
        ))
        assertFalse(BrowserMediaPackagePolicy.shouldReleaseQueue(
            BrowserMediaPackagePolicy.Action.DOWNLOAD_NOW, 0, true,
        ))
        assertFalse(BrowserMediaPackagePolicy.shouldReleaseQueue(
            BrowserMediaPackagePolicy.Action.DOWNLOAD_NOW, 1, false,
        ))
    }
}
