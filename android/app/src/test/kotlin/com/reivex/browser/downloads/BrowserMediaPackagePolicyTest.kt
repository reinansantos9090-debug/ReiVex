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

    @Test fun reviewKeepsOnlySupportedBoundedSamePageCandidatesAndDeduplicates() {
        val review = BrowserMediaPackagePolicy.review(listOf(
            candidate(),
            candidate(url = "https://cdn.test/audio.m4a", format = "audio"),
            candidate(url = "https://cdn.test/video.mp4#other"),
            candidate(url = "https://cdn.test/elsewhere.mp4", pageUrl = "https://other.test/watch"),
            candidate(url = "https://cdn.test/secret.mp4", credential = true),
            candidate(url = "https://cdn.test/huge.mp4", bytes = BrowserMediaPackagePolicy.MAX_KNOWN_BYTES + 1),
            candidate(url = "https://cdn.test/landing", targetAllowed = false),
        ), page, eligible = true)

        assertNotNull(review)
        assertEquals(listOf("https://cdn.test/video.mp4", "https://cdn.test/audio.m4a"),
            review!!.candidates.map { it.url })
        assertEquals(5, review.skipped)
    }

    @Test fun reviewRejectsInvalidContextAndBoundsCandidateWork() {
        assertNull(BrowserMediaPackagePolicy.review(listOf(candidate()), page, eligible = false))
        assertNull(BrowserMediaPackagePolicy.review(listOf(candidate()), "file:///private", eligible = true))
        val bounded = BrowserMediaPackagePolicy.review(List(97) { candidate(url = "https://cdn.test/$it.mp4") }, page, true)!!
        assertEquals(96, bounded.candidates.size)
        assertEquals(1, bounded.skipped)
        assertNull(BrowserMediaPackagePolicy.selected(bounded, bounded.candidates.take(6).map { it.url }.toSet()))
        assertNotNull(BrowserMediaPackagePolicy.selected(bounded, setOf("https://cdn.test/95.mp4")))
        val incompatible = BrowserMediaPackagePolicy.review(listOf(candidate(bytes = 0)), page, true)!!
        assertTrue(incompatible.candidates.isEmpty())
        assertEquals(1, incompatible.skipped)
    }

    @Test fun selectedItemsAreExplicitBoundedAndWithinKnownTotalLimit() {
        val review = BrowserMediaPackagePolicy.review(listOf(
            candidate(url = "https://cdn.test/a.mp4", bytes = BrowserMediaPackagePolicy.MAX_KNOWN_BYTES),
            candidate(url = "https://cdn.test/b.mp4", bytes = 1),
            candidate(url = "https://cdn.test/c.mp4", bytes = null),
        ), page, true)!!

        assertNull(BrowserMediaPackagePolicy.selected(review, emptySet()))
        assertNull(BrowserMediaPackagePolicy.selected(review, setOf("https://cdn.test/a.mp4", "https://cdn.test/b.mp4")))
        assertNull(BrowserMediaPackagePolicy.selected(review, setOf("https://unknown.test/x.mp4")))
        assertEquals(listOf("https://cdn.test/c.mp4"),
            BrowserMediaPackagePolicy.selected(review, setOf("https://cdn.test/c.mp4"))!!.map { it.url })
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
}
