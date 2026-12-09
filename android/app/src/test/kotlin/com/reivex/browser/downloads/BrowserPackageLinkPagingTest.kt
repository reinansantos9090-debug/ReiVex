package com.reivex.browser.downloads

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserPackageLinkPagingTest {
    private val paging = BrowserPackageLinkPaging()
    private val webView = Any()
    private val context = BrowserPackageLinkPaging.Context(
        pageUrl = "https://example.test/watch?episode=1",
        profileId = "profile-a",
        navigationEpoch = 7,
        webViewKey = webView,
    )

    private fun payload(
        cursor: BrowserPackageLinkPaging.Cursor,
        urls: List<Pair<String, String>>,
        scanned: Int = urls.size,
        skipped: Int = 0,
        done: Boolean = false,
        stale: Boolean = false,
    ): String {
        val links = JSONArray().apply {
            urls.forEach { (url, evidence) ->
                put(JSONObject().put("url", url).put("evidence", evidence).put("bytes", JSONObject.NULL))
            }
        }
        val result = JSONObject()
            .put("session", cursor.sessionId)
            .put("page", cursor.context.pageUrl)
            .put("position", cursor.position)
            .put("nextPosition", cursor.position + scanned)
            .put("links", links)
            .put("scanned", scanned)
            .put("skipped", skipped)
            .put("done", done)
            .put("stale", stale)
            .toString()
        // evaluateJavascript's ValueCallback receives JSON-encoded JavaScript output.
        return JSONObject.quote(result)
    }

    @Test fun readerAndUiShareAddressAndExecutionLimits() {
        val prefix = "https://example.test/"
        val maximum = context.copy(pageUrl = prefix + "x".repeat(4096 - prefix.length))
        assertNull(paging.readBlock(maximum))
        assertNotNull(paging.begin(maximum, userGesture = true))
        val overLimit = maximum.copy(pageUrl = maximum.pageUrl + "x")
        assertEquals(BrowserPackageLinkPaging.ReadBlock.ADDRESS_LENGTH, paging.readBlock(overLimit))
        assertNull(paging.begin(overLimit, userGesture = true))
        val invalidPort = context.copy(pageUrl = "https://example.test:65536/path")
        assertEquals(BrowserPackageLinkPaging.ReadBlock.HTTPS, paging.readBlock(invalidPort))
        assertNull(paging.begin(invalidPort, userGesture = true))
        assertEquals(BrowserPackageLinkPaging.ReadBlock.CUSTOM_HEADERS,
            paging.readBlock(context, hasCustomHeaders = true))
        assertEquals(BrowserPackageLinkPaging.ReadBlock.JAVASCRIPT,
            paging.readBlock(context, javaScriptEnabled = false))
        assertEquals(BrowserPackageLinkPaging.ReadBlock.CONTEXT,
            paging.readBlock(context.copy(privateMode = true)))
    }

    @Test fun claimedCompletionAtEitherBudgetStillHasMoreToRead() {
        val start = paging.begin(context, userGesture = true)!!
        val byNodes = paging.decode(context, start, userGesture = true, rawResult = payload(
            start, emptyList(), scanned = 4096, done = true,
        ))!!
        assertFalse(byNodes.finished)
        assertNotNull(byNodes.next)
        val next = byNodes.next!!
        val byLinks = paging.decode(context, next, userGesture = true, rawResult = payload(
            next, (0 until 48).map { "https://cdn.test/$it.mp4" to "extension" }, done = true,
        ))!!
        assertFalse(byLinks.finished)
        assertNotNull(byLinks.next)
    }

    @Test fun aBlankFirstBlockIsNotAnExhaustedReread() {
        assertTrue(paging.completionMessage(replacing = true, finished = false, newCount = 0)
            .contains("Você pode carregar mais"))
        assertFalse(paging.completionMessage(replacing = true, finished = true, newCount = 0)
            .contains("Você pode carregar mais"))
    }

    @Test fun pagesMoreThanTwoHundredAnchorsInBoundedBatchesAndSignalsCompletion() {
        var cursor = paging.begin(context, userGesture = true)!!
        val all = mutableListOf<String>()
        val batchSizes = mutableListOf<Int>()
        var pageCount = 0

        while (true) {
            assertNotNull(paging.script(context, cursor, userGesture = true))
            val start = all.size
            val batch = (start until minOf(start + 48, 200)).map {
                "https://cdn.test/clip-$it.mp4?token=$it" to "extension"
            }
            val result = paging.decode(
                context, cursor, userGesture = true,
                rawResult = payload(cursor, batch, scanned = batch.size, done = start + batch.size == 200),
            )!!
            pageCount++
            batchSizes += result.links.size
            all += result.links.map { it.url }
            assertFalse(result.invalidated)
            if (result.finished) {
                assertNull(result.next)
                break
            }
            assertNotNull(result.next)
            cursor = result.next!!
        }

        assertEquals(5, pageCount)
        assertEquals(listOf(48, 48, 48, 48, 8), batchSizes)
        assertEquals(200, all.size)
        assertEquals(200, all.toSet().size)
        assertTrue(all.any { it.endsWith("?token=0") })
        assertTrue(all.any { it.endsWith("?token=199") })
    }

    @Test fun scannerIsBoundedAndDoesNotInstallBridgeOrCollectAllAnchors() {
        val cursor = paging.begin(context, userGesture = true)!!
        val script = paging.script(context, cursor, userGesture = true)!!
        assertTrue(script.contains("createTreeWalker"))
        assertTrue(script.contains("NODE_BUDGET=4096"))
        assertTrue(script.contains("PAGE_SIZE=48"))
        assertTrue(script.contains("MAX_ANCESTORS=32"))
        assertTrue(script.contains("MAX_MUTATION_SCAN=128"))
        assertFalse(script.contains("Array.from"))
        assertFalse(script.contains("addJavascriptInterface"))
        assertTrue(script.contains("bytes:null"))

        val cleanup = paging.cleanupScript(cursor)
        assertTrue(cleanup.contains("state.observer.disconnect()"))
        assertTrue(cleanup.contains("state.session!=="))
    }

    @Test fun nodeBudgetTruncatesOneGestureAndStillReturnsAnAdvanceCursor() {
        var cursor = paging.begin(context, userGesture = true)!!
        val bounded = paging.decode(context, cursor, userGesture = true, rawResult = payload(
            cursor, emptyList(), scanned = 4096, skipped = 120, done = false,
        ))!!
        assertFalse(bounded.finished)
        assertFalse(bounded.invalidated)
        assertEquals(4096, bounded.scannedNodes)
        assertEquals(120, bounded.skippedAnchors)
        assertNotNull(bounded.next)

        cursor = bounded.next!!
        val remainder = paging.decode(context, cursor, userGesture = true, rawResult = payload(
            cursor, listOf("https://cdn.test/final.mp4?key=kept" to "extension"),
            scanned = 17, skipped = 16, done = true,
        ))!!
        assertTrue(remainder.finished)
        assertNull(remainder.next)
        assertEquals(listOf("https://cdn.test/final.mp4?key=kept"), remainder.links.map { it.url })
    }

    @Test fun responseLargerThanPageContractIsRejected() {
        val cursor = paging.begin(context, userGesture = true)!!
        val malformed = payload(cursor, (0..48).map {
            "https://cdn.test/clip-$it.mp4" to "extension"
        }, done = true)
        assertNull(paging.decode(context, cursor, userGesture = true, rawResult = malformed))
    }

    @Test fun invalidEvidenceCredentialsAndExternalSchemesAreDroppedAndQueriesRemainDistinct() {
        val cursor = paging.begin(context, userGesture = true)!!
        val result = paging.decode(context, cursor, userGesture = true, rawResult = payload(cursor, listOf(
            "https://cdn.test/file.mp4?token=one" to "extension",
            "https://cdn.test/file.mp4?token=two" to "extension",
            "https://cdn.test/no-evidence" to "extension",
            "ftp://cdn.test/file.mp4" to "extension",
            "https://user:pass@cdn.test/file.mp4" to "extension",
            "https://cdn.test/watch" to "download-attribute",
        ), done = true))!!

        assertEquals(listOf(
            "https://cdn.test/file.mp4?token=one",
            "https://cdn.test/file.mp4?token=two",
        ), result.links.map { it.url })
        assertEquals(4, result.skippedAnchors)
        assertTrue(result.links.all { it.knownBytes == null })
    }

    @Test fun skippedRowsStillAdvanceAndPaginationCursorIsBoundToNavigationProfileAndWebView() {
        var cursor = paging.begin(context, userGesture = true)!!
        val first = paging.decode(context, cursor, userGesture = true, rawResult = payload(
            cursor, emptyList(), scanned = 4, skipped = 4, done = false,
        ))!!
        assertEquals(4, first.scannedNodes)
        assertEquals(4, first.skippedAnchors)
        cursor = first.next!!

        assertNull(paging.script(context.copy(navigationEpoch = 8), cursor, userGesture = true))
        assertNull(paging.script(context.copy(profileId = "profile-b"), cursor, userGesture = true))
        assertNull(paging.script(context.copy(webViewKey = Any()), cursor, userGesture = true))
        assertNull(paging.script(context.copy(pageUrl = "https://example.test/other"), cursor, userGesture = true))
    }

    @Test fun stalePageInvalidatesCursorAndNeverReturnsLinks() {
        val cursor = paging.begin(context, userGesture = true)!!
        val result = paging.decode(
            context, cursor, userGesture = true,
            rawResult = payload(cursor, emptyList(), scanned = 0, done = false, stale = true),
        )!!
        assertTrue(result.invalidated)
        assertFalse(result.finished)
        assertTrue(result.links.isEmpty())
        assertNull(result.next)
        assertNull(paging.script(context, cursor, userGesture = true))
    }

    @Test fun privateNonHttpsSubframeAndMissingGestureCannotStartOrAdvance() {
        assertNull(paging.begin(context.copy(privateMode = true), userGesture = true))
        assertNull(paging.begin(context.copy(isMainFrame = false), userGesture = true))
        assertNull(paging.begin(context.copy(pageUrl = "http://example.test/watch"), userGesture = true))
        assertNull(paging.begin(context, userGesture = false))

        val cursor = paging.begin(context, userGesture = true)!!
        assertNull(paging.script(context, cursor, userGesture = false))
        assertNull(paging.decode(context, cursor, userGesture = false, rawResult = payload(cursor, emptyList())))
    }

    @Test fun aNewGestureSessionInvalidatesAnyAbandonedCursor() {
        val abandoned = paging.begin(context, userGesture = true)!!
        val active = paging.begin(context, userGesture = true)!!
        assertNull(paging.script(context, abandoned, userGesture = true))
        assertNotNull(paging.script(context, active, userGesture = true))
    }
}
