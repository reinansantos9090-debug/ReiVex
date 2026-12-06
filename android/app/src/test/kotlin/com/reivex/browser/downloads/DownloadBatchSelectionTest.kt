package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadBatchSelectionTest {
    @Test fun selectedLinesKeepOrderAndExactSignedAddresses() {
        val signed = "https://sample.invalid/file.zip?token=z%2Bb&x=3"
        val review = reviewDownloadBatch("https://sample.invalid/a\ninvalid\n$signed\nhttps://sample.invalid/b")
        val selected = review.selectedLinks(excludedLines = setOf(1, 4, 9))
        assertEquals(listOf(3), selected.map { it.line })
        assertEquals(signed, selected.single().url)
        assertTrue(review.selectedLinks(setOf(1, 3, 4)).isEmpty())
    }

    @Test fun visibleFiltersUseRealHostAndOnlyFinalSegmentCategory() {
        val signed = "https://cdn.sample.invalid/a.ZIP?token=z%2Bb&x=3"
        val review = reviewDownloadBatch(listOf(
            signed,
            "https://assets.sample.invalid/photo.JPG?filename=fake.zip",
            "https://cdn.sample.invalid/fetch?name=another.zip",
            "https://other.invalid/cdn.sample.invalid/folder.ZIP/down",
            "invalido",
        ).joinToString("\n"))
        assertEquals(listOf(1, 3), review.visibleLinks(" CDN.SAMPLE ", null).map { it.line })
        assertEquals(listOf(1), review.visibleLinks("", DownloadCategory.ARCHIVE).map { it.line })
        assertEquals(listOf(2), review.visibleLinks("", DownloadCategory.IMAGE).map { it.line })
        assertEquals(listOf(3, 4), review.visibleLinks("", DownloadCategory.OTHER).map { it.line })
        assertEquals(signed, review.visibleLinks("", DownloadCategory.ARCHIVE).single().url)
        assertEquals(mapOf(5 to DownloadBatchIssue.INVALID_LINK), review.issues)
    }

    @Test fun inversionChangesOnlyVisibleLinesAndPreservesGlobalOrder() {
        val first = "https://cdn.sample.invalid/one.zip?signature=a%2Fb"
        val second = "https://other.invalid/two.zip?key=value"
        val third = "https://cdn.sample.invalid/three.zip?signature=c"
        val review = reviewDownloadBatch(listOf(first, second, third).joinToString("\n"))
        val visible = review.visibleLinks("cdn", DownloadCategory.ARCHIVE)
        val previouslyExcluded = setOf(2, 3)
        val inverted = invertVisibleBatchSelection(previouslyExcluded, visible)
        assertEquals(setOf(1, 2), inverted)
        assertEquals(listOf(third), review.selectedLinks(inverted).map { it.url })
        assertEquals(previouslyExcluded, invertVisibleBatchSelection(inverted, visible))
        assertEquals(previouslyExcluded, invertVisibleBatchSelection(previouslyExcluded, emptyList()))
        assertEquals(listOf(first, second, third), review.selectedLinks(emptySet()).map { it.url })
    }

    @Test fun optionsDoNotCreateJobsWithAlreadyExpiredSchedule() {
        assertTrue(isValidBatchStart(0L, now = 100L))
        assertTrue(isValidBatchStart(101L, now = 100L))
        assertFalse(isValidBatchStart(100L, now = 100L))
        assertFalse(isValidBatchStart(99L, now = 100L))
    }
}
