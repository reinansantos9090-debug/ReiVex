package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DownloadStatePollerTest {
    @Test fun sharesStateReadsAcrossPartsAndRefreshesWithinThePausePollingInterval() {
        var now = 100L
        var downloading = true
        var reads = 0
        val poller = DownloadStatePoller(
            checkState = { reads++; downloading },
            elapsedMillis = { now },
        )

        assertTrue(poller.isDownloading())
        assertTrue(poller.isDownloading())
        assertEquals(1, reads)

        now += 249
        assertTrue(poller.isDownloading())
        assertEquals(1, reads)

        now += 1
        downloading = false
        assertFalse(poller.isDownloading())
        assertEquals(2, reads)
    }

    @Test fun commitChecksFreshStateInsteadOfATrueCachedRead() = runBlocking {
        var downloading = true
        var strictReads = 0
        var written = 0
        val transfer = DownloadRanges.Transfer(
            "http://127.0.0.1/file", emptyMap(), 0, 4, "\"fixture\"",
            DownloadGlobalLimiter { 0L }, "http://127.0.0.1/file",
            isDownloading = { true },
            isDownloadingStrict = { strictReads++; downloading },
            write = { written += it.size },
            sync = {},
            publish = { _, _, _ -> },
        )

        downloading = false
        assertFalse(transfer.commit(listOf(DownloadRanges.Part(0, ByteArray(4))), 0))
        assertEquals(1, strictReads)
        assertEquals(0, written)
        assertEquals(0L, transfer.position)
    }
}
