package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentMetadataWakeupTest {
    @Test fun preservesFirstSignalBeforeWaitAndCoalescesExtraAlerts() = runBlocking {
        val signal = TorrentMetadataWakeup()
        signal.notifyReceived()
        signal.notifyReceived()
        assertTrue(signal.awaitOrPoll(100L))
        assertFalse(signal.awaitOrPoll(2L))
    }

    @Test fun noAlertFallsBackToExistingPeriodicStatusCheck() = runBlocking {
        assertFalse(TorrentMetadataWakeup().awaitOrPoll(2L))
    }
}
