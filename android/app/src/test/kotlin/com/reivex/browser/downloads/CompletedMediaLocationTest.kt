package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class CompletedMediaLocationTest {
    @Test fun exactAuthorizedMediaMetadataCanShowFolderOrNameChange() {
        assertEquals(DownloadFileHealth.MOVED_OR_RENAMED,
            completedMediaLocationHealth("old.mp4", "a".repeat(64), "old.mp4", "b".repeat(64)))
        assertEquals(DownloadFileHealth.MOVED_OR_RENAMED,
            completedMediaLocationHealth("old.mp4", null, "new.mp4", null))
        assertEquals(null, completedMediaLocationHealth("old.mp4", null, "old.mp4", "b".repeat(64)))
    }

    @Test fun anEmptyResultWithoutOriginallyAppOwnedMetadataIsNotProofOfLoss() {
        assertEquals(DownloadFileHealth.MISSING_LOCAL, completedMediaMissingHealth(true))
        assertEquals(DownloadFileHealth.INDETERMINATE, completedMediaMissingHealth(false))
    }
}
