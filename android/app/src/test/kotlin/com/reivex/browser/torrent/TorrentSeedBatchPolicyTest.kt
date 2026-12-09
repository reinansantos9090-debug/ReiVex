package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TorrentSeedBatchPolicyTest {
    @Test fun doesNotTruncateEligibleCandidatesOverOneHundred() = runBlocking {
        val candidates = (1..147).map(Int::toString).toSet()
        val checked = mutableListOf<String>()
        val progress = mutableListOf<TorrentBatchSeedProgress>()
        val result = processTorrentSeedBatch(candidates, onProgress = { progress += it }) { id ->
            checked += id
            id != "130" // unavailable late item must be counted, not silently dropped
        }

        assertEquals(candidates.toList(), checked)
        assertEquals(TorrentBatchSeedResult(146, 1), result)
        assertEquals(TorrentBatchSeedProgress(147, 147, 146), progress.last())
        assertEquals((0..147).toList(), progress.map { it.checked })
    }

    @Test fun stopKeepsAdmittedItemsAndSeparatesCandidatesNeverChecked() = runBlocking {
        var stop = false
        val candidates = (1..130).map(Int::toString).toSet()
        val checked = mutableListOf<String>()
        val result = processTorrentSeedBatch(candidates, stopRequested = { stop }) { id ->
            checked += id
            if (id == "37") stop = true
            id != "3"
        }
        assertEquals((1..37).map(Int::toString), checked)
        assertEquals(TorrentBatchSeedResult(36, 1, 93), result)
    }
}
