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
        assertNull(BrowserMediaPackagePolicy.selected(next, emptySet()))
        val emptyAfterCompleteReread = BrowserMediaPackagePolicy.replaceWithLocalRead(next, emptyList(), finished = true)
        assertTrue(emptyAfterCompleteReread.candidates.isEmpty())
        assertFalse(emptyAfterCompleteReread.candidatesMayBeTruncated)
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
