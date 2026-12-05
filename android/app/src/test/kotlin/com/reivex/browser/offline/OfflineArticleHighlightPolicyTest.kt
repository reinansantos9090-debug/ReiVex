package com.reivex.browser.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineArticleHighlightPolicyTest {
    private val page = OfflineArticleHighlightPolicy.PageKey("normal-profile", "saved-page-1")

    @Test fun storesExactOffsetsAndValidatesStableText() {
        val text = "  One\n  exact article passage.  "
        val start = text.indexOf("exact")
        val highlight = OfflineArticleHighlightPolicy.create(page, text, start, start + 5)!!
        assertEquals(start, highlight.start)
        assertEquals("exact", highlight.snippet)
        assertTrue(OfflineArticleHighlightPolicy.validate(highlight, page, text).accepted)
        assertEquals(OfflineArticleHighlightPolicy.Rejection.STALE_PAGE,
            OfflineArticleHighlightPolicy.validate(highlight, page, text + " changed").rejection)
    }

    @Test fun bindsHighlightToProfileAndPage() {
        val text = "article"
        val highlight = OfflineArticleHighlightPolicy.create(page, text, 0, 4)!!
        assertEquals(OfflineArticleHighlightPolicy.Rejection.STALE_PAGE,
            OfflineArticleHighlightPolicy.validate(highlight, page.copy(profileId = "other"), text).rejection)
        assertEquals(OfflineArticleHighlightPolicy.Rejection.STALE_PAGE,
            OfflineArticleHighlightPolicy.validate(highlight, page.copy(pageId = "other"), text).rejection)
        assertNotEquals(OfflineArticleHighlightPolicy.articleFingerprint(page, text),
            OfflineArticleHighlightPolicy.articleFingerprint(page, "Article"))
    }

    @Test fun rejectsInvalidRangesBlankSelectionAndSplitSurrogatePairs() {
        val text = "a\uD83D\uDE03b"
        assertNull(OfflineArticleHighlightPolicy.create(page, text, 2, 3))
        assertNull(OfflineArticleHighlightPolicy.create(page, text, 1, 2))
        assertNull(OfflineArticleHighlightPolicy.create(page, "   ", 0, 3))
        assertNull(OfflineArticleHighlightPolicy.create(page, text, -1, 1))
        assertNull(OfflineArticleHighlightPolicy.create(page, text, 1, text.length + 1))
    }

    @Test fun snippetsAreBoundedWithoutSplittingSurrogatePair() {
        val text = "x".repeat(OfflineArticleHighlightPolicy.MAX_SNIPPET_CHARS - 1) + "\uD83D\uDE03tail"
        val item = OfflineArticleHighlightPolicy.create(page, text, 0, text.length)!!
        assertEquals(OfflineArticleHighlightPolicy.MAX_SNIPPET_CHARS - 1, item.snippet.length)
        assertFalse(Character.isHighSurrogate(item.snippet.last()))
    }

    @Test fun setRejectsOverlapsButAllowsAdjacentRangesAndCapsCount() {
        val text = "abcdefgh"
        val first = OfflineArticleHighlightPolicy.create(page, text, 0, 3)!!
        val adjacent = OfflineArticleHighlightPolicy.create(page, text, 3, 5)!!
        val overlap = OfflineArticleHighlightPolicy.create(page, text, 2, 4)!!
        assertTrue(OfflineArticleHighlightPolicy.validateSet(listOf(first, adjacent), page, text).accepted)
        assertEquals(OfflineArticleHighlightPolicy.Rejection.OVERLAP,
            OfflineArticleHighlightPolicy.validateSet(listOf(first, overlap), page, text).rejection)
        val excessive = List(OfflineArticleHighlightPolicy.MAX_HIGHLIGHTS + 1) { first }
        assertEquals(OfflineArticleHighlightPolicy.Rejection.TOO_MANY,
            OfflineArticleHighlightPolicy.validateSet(excessive, page, text).rejection)
    }
}
