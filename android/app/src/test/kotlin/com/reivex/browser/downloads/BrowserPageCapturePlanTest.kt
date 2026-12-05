package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrowserPageCapturePlanTest {
    @Test fun coversEveryRowOnceAndClampsLastScroll() {
        for (height in 1..1500) {
            val slices = BrowserPageCapturePlan.slices(100, 200, height) ?: error("no plan for $height")
            var nextRow = 0
            for (slice in slices) {
                assertEquals(nextRow, slice.outputTop)
                assertTrue(slice.newRows > 0)
                assertTrue(slice.sourceTop >= 0)
                assertTrue(slice.sourceTop + slice.newRows <= 200)
                assertTrue(slice.scrollY <= (height - 200).coerceAtLeast(0))
                if (nextRow != 0) assertEquals(BrowserPageCapturePlan.OVERLAP, slice.verifyRows)
                nextRow = slice.outputBottom
            }
            assertEquals(height, nextRow)
            assertEquals((height - 200).coerceAtLeast(0), slices.last().scrollY)
        }
    }

    @Test fun refusesBudgetOrSliceOverflowWithoutPartialOutput() {
        assertNull(BrowserPageCapturePlan.slices(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        assertNull(BrowserPageCapturePlan.slices(100, 200, 400, pixelBudget = 59_999))
        assertNotNull(BrowserPageCapturePlan.slices(100, 200, 400, pixelBudget = 60_000))
        assertNull(BrowserPageCapturePlan.slices(1, 50, 1000))
        assertNull(BrowserPageCapturePlan.slices(1, BrowserPageCapturePlan.OVERLAP, 20))
    }

    @Test fun requiresTheSameProfileTabNavigationUrlAndWebView() {
        val view = Any()
        val page = PageCaptureDocument("default", "1", 7, "https://example.test/", view)
        assertTrue(page.matches(page.copy()))
        assertFalse(page.matches(page.copy(profileId = "work")))
        assertFalse(page.matches(page.copy(tabId = "2")))
        assertFalse(page.matches(page.copy(epoch = 8)))
        assertFalse(page.matches(page.copy(url = page.url + "#fragment")))
        assertFalse(page.matches(page.copy(viewToken = Any())))
        assertFalse(page.matches(null))
    }

    @Test fun rejectsChangedGeometryAndStaleCallbacksBeforeAnyFurtherSlice() = runBlocking {
        val slices = BrowserPageCapturePlan.slices(100, 200, 400)!!
        var height: Int? = 400
        var position = 0
        var captured = 0
        try {
            capturePageSlices(slices, 400, { height }, { position }, { position = it },
                awaitFrame = {},
                copy = { _, validate ->
                    if (captured++ == 1) height = null
                    validate()
                },
                atEnd = { true },
                stabilize = {},
            )
            fail("accepted an invalidated callback")
        } catch (_: BrowserPageCaptureAbort) {
            assertEquals(2, captured)
        }
    }

    @Test fun rejectsScrollClampingAndLatePageGrowth() = runBlocking {
        val slices = BrowserPageCapturePlan.slices(100, 200, 400)!!
        var position = 0
        for (clamped in listOf(true, false)) {
            try {
                capturePageSlices(slices, 400, { 400 }, { position },
                    scrollTo = { position = if (clamped) it.coerceAtMost(10) else it },
                    awaitFrame = {},
                    copy = { _, validate -> validate() },
                    atEnd = { false },
                    stabilize = {},
                )
                fail("accepted a truncated page")
            } catch (_: BrowserPageCaptureAbort) {
                assertTrue(clamped || position == 200)
            }
        }
    }
}
