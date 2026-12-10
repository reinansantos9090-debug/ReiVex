package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadManualServicePolicyTest {
    @Test fun stoppedGatePersistsAndInvalidatesOlderWorkerRequestsEvenAfterRestart() {
        val original = DownloadServiceAdmission()
        assertTrue(original.accepts(0L))
        val stopped = original.changed(false)
        assertFalse(stopped.accepts(null))
        assertFalse(stopped.accepts(stopped.revision))
        assertEquals(stopped, stopped.changed(false))
        val restarted = stopped.changed(true)
        assertFalse(restarted.accepts(original.revision))
        assertFalse(restarted.accepts(stopped.revision))
        assertTrue(restarted.accepts(restarted.revision))
        assertTrue(restarted.accepts(null)) // pre-upgrade pending work still supported.
    }

    @Test fun idleDelayIsBoundedAndDefaultsToImmediate() {
        assertEquals(DownloadIdleDelay.NONE, DownloadIdleDelay.fromStored("old"))
        assertEquals(0L, DownloadIdleDelay.fromStored(null).milliseconds)
        assertEquals(5_000L, DownloadIdleDelay.fromStored("SHORT").milliseconds)
        assertEquals(15_000L, DownloadIdleDelay.fromStored("LONG").milliseconds)
    }

    @Test fun newOptInDoesNotCloseInterfaceOrCleanOldHistory() {
        assertFalse(DownloadQueueDrainActions.shouldRun(0L, 2_000L))
        assertFalse(DownloadQueueDrainActions.shouldRun(2_000L, 2_000L))
        assertTrue(DownloadQueueDrainActions.shouldRun(1_000L, 2_000L))
        assertTrue(DownloadQueueDrainActions.isFresh(1_000L, 11_000L))
        assertFalse(DownloadQueueDrainActions.isFresh(1_000L, 11_001L))
        assertFalse(DownloadQueueDrainActions.isFresh(10_000L, 9_999L))
    }
}
