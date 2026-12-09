package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class TorrentCommandPolicyTest {
    private fun job(phase: TorrentPhase) = TorrentJob("id", "Torrent", phase, 100, 100)
    private val options = TorrentOptions(seeding = true)

    @Test fun onlyReadyFullyStagedDownloadsCanRequestManualSeeding() {
        assertTrue(canRequestBatchSeed(job(TorrentPhase.READY), options))
        assertFalse(canRequestBatchSeed(job(TorrentPhase.SAVED), options))
        assertFalse(canRequestBatchSeed(job(TorrentPhase.READY).copy(downloaded = 99), options))
        assertFalse(canRequestBatchSeed(job(TorrentPhase.READY).copy(seedPending = true), options))
        assertFalse(canRequestBatchSeed(job(TorrentPhase.READY), options.copy(seeding = false)))
        assertFalse(canRequestBatchSeed(job(TorrentPhase.READY).copy(seedBytes = 100), options.copy(seedRatioPercent = 100)))
    }
    @Test fun commandsNeverResumePausedOrCompletedRows() {
        assertTrue(job(TorrentPhase.DOWNLOADING).acceptsEngineCommand(TorrentEngineCommand.RECHECK))
        assertFalse(job(TorrentPhase.PAUSED).acceptsEngineCommand(TorrentEngineCommand.RECHECK))
        assertFalse(job(TorrentPhase.READY).acceptsEngineCommand(TorrentEngineCommand.ANNOUNCE))
        assertFalse(job(TorrentPhase.READY).copy(seedPending = true, seedingNow = true).acceptsEngineCommand(TorrentEngineCommand.RECHECK))
        assertTrue(job(TorrentPhase.READY).copy(seedPending = true, seedingNow = true).acceptsEngineCommand(TorrentEngineCommand.ANNOUNCE))
    }

    @Test fun commandsCannotEscapeWorkerInstanceOrBeSubmittedTwice() = runBlocking {
        val channel = TorrentEngineCommandInbox()
        val old = channel.open("id")
        val first = channel.submit("id", TorrentEngineCommand.RECHECK)!!
        assertEquals(null, channel.submit("id", TorrentEngineCommand.ANNOUNCE))
        assertEquals(first, channel.take(old))
        channel.close(old)
        assertEquals(TorrentEngineResult.UNAVAILABLE, first.result.await())
        val next = channel.open("id")
        val request = channel.submit("id", TorrentEngineCommand.ANNOUNCE)!!
        assertEquals(null, channel.take(old))
        assertEquals(request, channel.take(next))
        channel.finish(next, request, TorrentEngineResult.REQUESTED)
        assertEquals(TorrentEngineResult.REQUESTED, request.result.await())
    }
}
