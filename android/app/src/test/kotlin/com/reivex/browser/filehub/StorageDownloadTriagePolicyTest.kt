package com.reivex.browser.filehub

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageDownloadTriagePolicyTest {
    private fun record(
        id: String,
        bytes: Long? = 10,
        completedAt: Long? = 100,
        present: Boolean = true,
        complete: Boolean = true,
    ) = StorageDownloadTriagePolicy.Record(id, present, complete, bytes, completedAt)

    @Test fun largeSelectionUsesKnownSizeAndStableDescendingOrder() {
        val records = listOf(record("small", 99), record("b", 500), record("a", 500),
            record("unknown", null), record("incomplete", 999, complete = false),
            record("missing", 999, present = false))
        assertEquals(listOf("a", "b"), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.LARGE, minimumBytes = 500)))
    }

    @Test fun olderSelectionRequiresRealCompletionTimestampAndUsesOldestFirst() {
        val records = listOf(record("new", completedAt = 20), record("old-b", completedAt = 5),
            record("old-a", completedAt = 5), record("unknown-time", completedAt = null))
        assertEquals(listOf("old-a", "old-b"), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.OLDER,
                completedAtOrBeforeEpochMillis = 5)))
        assertEquals(emptyList<String>(), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.OLDER)))
    }

    @Test fun duplicateOrInvalidIdentitiesAreNotActionableAndResultCountIsBounded() {
        val records = (0..StorageDownloadTriagePolicy.MAX_RESULTS).map { record("id-$it", bytes = 1000L - it) } +
            listOf(record("duplicate"), record("duplicate"), record(" "))
        val result = StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.LARGE, minimumBytes = 0,
                limit = StorageDownloadTriagePolicy.MAX_RESULTS + 10))
        assertEquals(StorageDownloadTriagePolicy.MAX_RESULTS, result.size)
        assertEquals(false, "duplicate" in result)
    }

    @Test fun zeroOrNegativeLimitsAndInvalidLargeThresholdReturnNothing() {
        val records = listOf(record("x"))
        assertEquals(emptyList<String>(), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.LARGE, limit = 0)))
        assertEquals(emptyList<String>(), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.LARGE, minimumBytes = -1)))
        assertEquals(emptyList<String>(), StorageDownloadTriagePolicy.select(records,
            StorageDownloadTriagePolicy.Options(StorageDownloadTriagePolicy.Category.LARGE, limit = -5)))
    }
}
