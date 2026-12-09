package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserGuideCollectionPolicyTest {
    private var clock = 10_000L
    private val policy = BrowserGuideCollectionPolicy { clock }
    private val normal = BrowserGuideCollectionPolicy.Audience(DEFAULT_BROWSER_PROFILE_ID, true, false, true)
    private val private = normal.copy(privateMode = true)

    private fun scope(
        id: String, page: String = "https://books.example.test/$id", token: BrowserGuideCollectionPolicy.DocumentToken = BrowserGuideCollectionPolicy.DocumentToken(),
    ) = BrowserGuideCollectionPolicy.Scope(DEFAULT_BROWSER_PROFILE_ID, id, page, token)

    private fun link(
        url: String, format: String = "file", credential: Boolean = false, hidden: Boolean = false,
    ) = BrowserGuideCollectionPolicy.Candidate(
        BrowserPackageLinkPaging.Link(url, format, knownBytes = 60), credential, hidden,
    )

    private val pdf = link("https://cdn.example.test/Book.PDF")
    private val epub = link("https://cdn.example.test/Book.epub")

    private fun publish(
        page: BrowserGuideCollectionPolicy.Scope,
        entries: List<BrowserGuideCollectionPolicy.Candidate>,
        more: Boolean = false,
    ) = policy.publish(checkNotNull(policy.begin(normal, page, true)), normal, page, entries, more)

    @Test fun aggregatesOnlyExplicitlySelectedStillOpenDocumentsAndLabelsExactDuplicates() {
        val a = scope("a", "https://BOOKS.example.test/books/a")
        val b = scope("b", "https://texts.example.test/books/b")
        val c = scope("c")
        val neverRead = scope("not-collected")
        publish(a, listOf(pdf, epub, pdf), more = true)
        publish(b, listOf(pdf, link("https://cdn.example.test/book.pdf")))
        publish(c, listOf(link("https://cdn.example.test/other.zip")))
        val current = listOf(a, b, c, neverRead)
        assertEquals(listOf("a", "b", "c"), policy.availablePages(normal, current).map { it.origin.tabId })
        val review = checkNotNull(policy.review(normal, current, listOf("b", "a")))
        assertEquals(listOf("b", "a"), review.pages.map { it.origin.tabId })
        assertEquals("books.example.test", review.pages.last().origin.host)
        assertEquals(2, review.pages.last().linkCount)
        assertEquals(1, review.pages.last().omittedCount)
        assertTrue(review.pages.last().hasMoreAnchors)
        assertEquals(listOf(pdf.anchor.url, "https://cdn.example.test/book.pdf", epub.anchor.url),
            review.links.map { it.link.url })
        assertEquals(listOf("b", "a"), review.links.first().origins.map { it.tabId })
        assertNull(policy.review(normal, current, listOf("a", neverRead.tabId)))
    }

    @Test fun rejectsCredentialsSigningCluesHiddenAnchorsAdsAndStreamingSegments() {
        val a = scope("a")
        val root = "https://cdn.example.test"
        val rejected = listOf(
            link("$root/private.pdf", credential = true),
            link("$root/hidden.pdf", hidden = true),
            link("$root/book.pdf?download=true"),
            link("$root/book.pdf?"),
            link("$root/book.pdf#"),
            link("$root/book.pdf#chapter"),
            link("$root/access_token/book.pdf"),
            link("$root/%73igned/book.pdf"),
            link("https://user:pass@cdn.example.test/book.pdf"),
            link("http://cdn.example.test/book.pdf"),
            link("https://cdn.example.test:9443/book.pdf"),
            link("https://127.0.0.1/book.pdf"),
            link("https://127.1/book.pdf"),
            link("https://cdn.local/book.pdf"),
            link("https://cdn.example.test./book.pdf"),
            link("https://[::1]/book.pdf"),
            link("$root/book%0A.pdf"),
            link("$root/book%5C.pdf"),
            link("$root/book%EF%BB%BF.pdf"),
            link("$root/files/%2e%2e/book.pdf"),
            link("$root/ad/banner.pdf"),
            link("$root/landing.html"),
            link("$root/download"),
            link("$root/manifest.mpd", "dash"),
            link("$root/manifest.m3u8", "hls"),
            link("$root/init.mp4", "video"),
            link("$root/frag-22.mp4", "video"),
            link("$root/chunk001.mp4", "video"),
            link("$root/001.m4s", "video"),
            link("$root/movie.ts", "video"),
            link("$root/read.pdf", "video"), // Contradictory reported format is not promoted.
        )
        val result = publish(a, rejected + listOf(pdf, link("$root/movie.mp4", "video")))
            as BrowserGuideCollectionPolicy.Publish.Stored
        assertEquals(rejected.size, result.page.omittedCount)
        val review = checkNotNull(policy.review(normal, listOf(a), listOf("a")))
        assertEquals(listOf(pdf.anchor.url, "$root/movie.mp4"), review.links.map { it.link.url })
        assertEquals(listOf("file", "video"), review.links.map { it.link.format })
    }

    @Test fun requiresExplicitGestureDefaultForegroundProfileAndSafeExactPage() {
        val a = scope("a")
        assertNull(policy.begin(normal, a, userGesture = false))
        assertNull(policy.begin(normal.copy(resumed = false), a, true))
        assertNull(policy.begin(normal.copy(profileAvailable = false), a, true))
        assertNull(policy.begin(private, a, true))
        assertNull(policy.begin(normal.copy(profileId = "work"), a.copy(profileId = "work"), true))
        assertNull(policy.begin(normal, a.copy(profileId = "work"), true))
        assertNull(policy.begin(normal, a.copy(tabId = "a/unsafe"), true))
        assertNull(policy.begin(normal, a.copy(pageUrl = "http://books.example.test/a"), true))
        assertNull(policy.begin(normal, a.copy(pageUrl = a.pageUrl + "?signed=secret"), true))
        assertNull(policy.begin(normal, a.copy(pageUrl = a.pageUrl + "#article"), true))
        assertNotNull(policy.begin(normal, a, true))
    }

    @Test fun oldCallbackCannotReplaceNewReadAcrossReloadSwitchOrPageChange() {
        val a = scope("a")
        val reloaded = a.copy(documentToken = BrowserGuideCollectionPolicy.DocumentToken())
        val old = checkNotNull(policy.begin(normal, a, true))
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(old, normal, reloaded, listOf(pdf), false))
        val next = checkNotNull(policy.begin(normal, reloaded, true))
        policy.cancel(old)
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(old, normal, reloaded, listOf(pdf), false))
        assertTrue(policy.publish(next, normal, reloaded, listOf(epub), false) is
            BrowserGuideCollectionPolicy.Publish.Stored)
        val otherTab = scope("b")
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(checkNotNull(policy.begin(normal, reloaded, true)), normal, otherTab, listOf(pdf), false))
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(checkNotNull(policy.begin(normal, reloaded, true)), normal,
                reloaded.copy(pageUrl = reloaded.pageUrl + "/next"), listOf(pdf), false))
        assertEquals(listOf(epub.anchor.url), checkNotNull(policy.review(normal, listOf(reloaded), listOf("a")))
            .links.map { it.link.url })
        assertNull(policy.review(normal, listOf(a), listOf("a")))
    }

    @Test fun closeReopenAndPrivateOrProfileSwitchInvalidateStorageAndPendingPublication() {
        val a = scope("a")
        val b = scope("b")
        publish(a, listOf(pdf))
        val closing = checkNotNull(policy.begin(normal, a, true))
        policy.invalidateTab(a.tabId)
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(closing, normal, a, listOf(pdf), false))
        assertNull(policy.review(normal, listOf(a.copy(documentToken = BrowserGuideCollectionPolicy.DocumentToken())), listOf("a")))

        publish(a, listOf(pdf))
        val pending = checkNotNull(policy.begin(normal, b, true))
        assertTrue(policy.availablePages(private, listOf(a, b)).isEmpty())
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(pending, normal, b, listOf(epub), false))
        assertTrue(policy.availablePages(normal, listOf(a, b)).isEmpty())

        publish(a, listOf(pdf))
        assertNull(policy.review(normal.copy(profileId = "another-workspace"), listOf(a), listOf("a")))
        assertTrue(policy.availablePages(normal, listOf(a)).isEmpty())
    }

    @Test fun foregroundCancellationExpiryAndBackwardClockAreFailClosed() {
        val page = scope("a")
        publish(page, listOf(pdf))
        val first = checkNotNull(policy.begin(normal, page, true))
        policy.cancelPending()
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(first, normal, page, listOf(epub), false))
        val second = checkNotNull(policy.begin(normal, page, true))
        clock += 5_000
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            policy.publish(second, normal, page, listOf(epub), false))
        assertEquals(1, policy.availablePages(normal, listOf(page)).size)
        clock += BrowserGuideCollectionPolicy.DRAFT_TTL_MS
        assertTrue(policy.availablePages(normal, listOf(page)).isEmpty())
        publish(page, listOf(epub))
        clock -= 1
        assertTrue(policy.availablePages(normal, listOf(page)).isEmpty())
        assertNull(policy.review(normal, listOf(page), listOf(page.tabId)))
    }

    @Test fun countAndByteQuotasNeverEvictOrSilentlyReplaceExistingDrafts() {
        val tabs = (0..BrowserGuideCollectionPolicy.MAX_DRAFTS).map { scope("guide-$it") }
        tabs.dropLast(1).forEach { assertTrue(publish(it, listOf(pdf)) is BrowserGuideCollectionPolicy.Publish.Stored) }
        assertEquals(BrowserGuideCollectionPolicy.Publish.Capacity, publish(tabs.last(), listOf(epub)))
        assertEquals(BrowserGuideCollectionPolicy.MAX_DRAFTS, policy.availablePages(normal, tabs).size)
        assertEquals(BrowserGuideCollectionPolicy.Publish.Stale,
            publish(tabs.first(), List(BrowserGuideCollectionPolicy.MAX_LINKS_PER_PAGE + 1) { epub }))
        assertTrue(publish(tabs.first(), listOf(epub)) is BrowserGuideCollectionPolicy.Publish.Stored)

        policy.clear()
        val large = (0 until BrowserGuideCollectionPolicy.MAX_LINKS_PER_PAGE).map {
            link("https://cdn.example.test/$it-" + "x".repeat(1940) + ".pdf")
        }
        publish(tabs[0], large)
        publish(tabs[1], large)
        publish(tabs[2], listOf(epub))
        assertEquals(BrowserGuideCollectionPolicy.Publish.Capacity, publish(tabs[2], large))
        assertEquals(epub.anchor.url,
            checkNotNull(policy.review(normal, tabs, listOf(tabs[2].tabId))).links.single().link.url)
    }

    @Test fun rejectsAmbiguousSelectionsAndInvalidatesUnlistedOrChangedDocumentsTogether() {
        val a = scope("a")
        val b = scope("b")
        publish(a, listOf(pdf))
        publish(b, listOf(epub))
        assertNull(policy.review(normal, listOf(a, a, b), listOf("a")))
        assertNull(policy.review(normal, listOf(a, b), listOf("a", "a")))
        assertTrue(policy.availablePages(normal, listOf(a.copy(documentToken = BrowserGuideCollectionPolicy.DocumentToken()))).isEmpty())
        assertTrue(policy.availablePages(normal, listOf(a, b)).isEmpty())
    }
}
