package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentWatchScanWindowTest {
    @Test fun subsequentRunReachesBeyondFirst2048RowsAndWrapsAtEnd() {
        val first = TorrentWatchScanWindow(0)
        repeat(2048) {
            assertTrue(first.canInspect)
            first.inspected(it)
        }
        assertFalse(first.canInspect)
        val second = TorrentWatchScanWindow(first.nextRow)
        assertEquals(2048, second.nextRow)
        second.inspected(2048)
        assertTrue(second.canInspect)
        second.endOfDirectory()
        assertEquals(0, second.nextRow)
    }

    @Test fun rejectedDescriptorsStillConsumeImportBudget() {
        val window = TorrentWatchScanWindow(200)
        repeat(24) {
            assertTrue(window.canInspect)
            window.inspected(200 + it)
            window.attemptedImport()
        }
        assertFalse(window.canInspect)
        assertEquals(224, window.nextRow)
    }
}
