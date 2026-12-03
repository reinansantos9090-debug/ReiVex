package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadListStatusTest {
    @Test fun theSingleListKeepsQueueStatesAndHistoryDistinct() {
        assertTrue(DownloadListStatus.ACTIVE.matches("VERIFYING", 0))
        assertTrue(DownloadListStatus.WAITING.matches("WAITING", 0))
        assertFalse(DownloadListStatus.WAITING.matches("WAITING", 123))
        assertTrue(DownloadListStatus.RETRYING.matches("WAITING", 123))
        assertTrue(DownloadListStatus.PAUSED.matches("PAUSED", 0))
        assertTrue(DownloadListStatus.FAILED.matches("CORRUPT", 0))
        assertFalse(DownloadListStatus.UNFINISHED.matches("CANCELLED", 0))
        assertFalse(DownloadListStatus.COMPLETED.matches("WAITING", 123))
        assertTrue(DownloadListStatus.COMPLETED.matches("COMPLETE", 0))
        assertTrue(DownloadListStatus.ALL.matches("CANCELLED", 0))
    }
}
