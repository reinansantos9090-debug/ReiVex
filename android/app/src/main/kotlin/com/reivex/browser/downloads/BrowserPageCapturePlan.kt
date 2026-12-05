package com.reivex.browser.downloads

internal data class PageCaptureDocument(
    val profileId: String, val tabId: String, val epoch: Int, val url: String, val viewToken: Any,
) {
    fun matches(current: PageCaptureDocument?): Boolean =
        current != null && viewToken === current.viewToken && profileId == current.profileId &&
            tabId == current.tabId && epoch == current.epoch && url == current.url
}

internal object BrowserPageCapturePlan {
    const val MAX_PIXELS = 8_000_000L
    const val MAX_SLICES = 12
    const val OVERLAP = 24

    data class Slice(val scrollY: Int, val outputTop: Int, val outputBottom: Int) {
        val newRows: Int get() = outputBottom - outputTop
        val sourceTop: Int get() = outputTop - scrollY
        val verifyRows: Int get() = minOf(sourceTop, OVERLAP)
    }

    fun slices(width: Int, viewport: Int, document: Int, pixelBudget: Long = MAX_PIXELS): List<Slice>? {
        if (width <= 0 || viewport <= OVERLAP || document <= 0) return null
        val workingPixels = width.toLong() * (viewport.toLong() + document)
        if (workingPixels > minOf(MAX_PIXELS, pixelBudget)) return null
        val maxScroll = (document - viewport).coerceAtLeast(0)
        return buildList {
            var covered = 0
            while (covered < document) {
                if (size == MAX_SLICES) return null
                val top = if (covered == 0) 0 else minOf(covered - OVERLAP, maxScroll)
                val end = minOf(top + viewport, document)
                if (end <= covered) return null
                add(Slice(top, covered, end))
                covered = end
            }
        }
    }
}

internal class BrowserPageCaptureAbort(message: String) : Exception(message)

/** Checks the live context before moving, after drawing, and before accepting every slice. */
internal suspend fun <Geometry> capturePageSlices(
    plan: List<BrowserPageCapturePlan.Slice>,
    baseline: Geometry,
    current: () -> Geometry?,
    position: () -> Int,
    scrollTo: (Int) -> Unit,
    awaitFrame: suspend () -> Unit,
    copy: suspend (BrowserPageCapturePlan.Slice, validate: () -> Unit) -> Unit,
    atEnd: () -> Boolean,
    stabilize: suspend () -> Unit,
) {
    fun validate(expected: Int? = null) {
        if (current() != baseline || expected != null && position() != expected) {
            throw BrowserPageCaptureAbort("A página mudou durante a captura. Tente novamente em uma página estável.")
        }
    }
    for (slice in plan) {
        validate()
        scrollTo(slice.scrollY)
        awaitFrame()
        validate(slice.scrollY)
        copy(slice) { validate(slice.scrollY) }
        validate(slice.scrollY)
    }
    stabilize()
    validate(plan.last().scrollY)
    if (!atEnd()) throw BrowserPageCaptureAbort("A página continuou crescendo. A captura foi cancelada.")
}
