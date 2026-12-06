package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadRangeInspectionTest {
    @Test fun onlyObservedReadsForTheSelectedGenerationReachThePanel() {
        assertNull(DownloadRangeInspection.begin("chosen", 1, 0L, 99L))
        val review = DownloadRangeInspection.open("chosen", 2)
        try {
            assertNull(DownloadRangeInspection.begin("another", 2, 0L, 10L))
            assertNull(DownloadRangeInspection.begin("chosen", 1, 0L, 10L))
            val reading = DownloadRangeInspection.begin("chosen", 2, 10L, 20L)
            assertNotNull(reading)
            assertEquals(listOf(DownloadSegmentDetailsPolicy.ByteRange(10L, 20L)),
                DownloadRangeInspection.samples.value?.active?.map { it.range })
            DownloadRangeInspection.end(reading)
            assertEquals(true, DownloadRangeInspection.samples.value?.observed)
            assertEquals(0, DownloadRangeInspection.samples.value?.active?.size)
        } finally {
            DownloadRangeInspection.close(review)
        }
        assertNull(DownloadRangeInspection.samples.value)
    }

    @Test fun anOldReadCannotMutateANewReview() {
        val old = DownloadRangeInspection.open("same", 2)
        val reading = DownloadRangeInspection.begin("same", 2, 0L, 20L)
        val current = DownloadRangeInspection.open("same", 2)
        try {
            DownloadRangeInspection.close(old)
            DownloadRangeInspection.end(reading)
            assertEquals(current, DownloadRangeInspection.samples.value?.lease)
            assertEquals(false, DownloadRangeInspection.samples.value?.observed)
        } finally {
            DownloadRangeInspection.close(current)
        }
    }
}
