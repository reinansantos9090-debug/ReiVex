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

    @Test fun optionsDoNotCreateJobsWithAlreadyExpiredSchedule() {
        assertTrue(isValidBatchStart(0L, now = 100L))
        assertTrue(isValidBatchStart(101L, now = 100L))
        assertFalse(isValidBatchStart(100L, now = 100L))
        assertFalse(isValidBatchStart(99L, now = 100L))
    }
}
