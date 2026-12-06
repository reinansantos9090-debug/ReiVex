package com.reivex.browser.downloads

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferCenterPolicyTest {
    @Test fun classifiesActualQueueStatesWithoutIncludingHistory() {
        assertEquals(TransferBucket.WAITING, TransferBucket.from("QUEUED", 0))
        assertEquals(TransferBucket.WAITING, TransferBucket.from("WAITING", 0))
        assertEquals(TransferBucket.RETRYING, TransferBucket.from("WAITING", 321))
        assertEquals(TransferBucket.RUNNING, TransferBucket.from("DOWNLOADING", 0))
        assertEquals(TransferBucket.RUNNING, TransferBucket.from("SAVING", 0))
        assertEquals(TransferBucket.PAUSED, TransferBucket.from("PAUSED", 0))
        assertEquals(TransferBucket.ATTENTION, TransferBucket.from("CORRUPT", 0))
        assertNull(TransferBucket.from("COMPLETE", 0))
        assertNull(TransferBucket.from("CANCELLED", 0))
    }

    @Test fun schedulesListOnlyFutureUserSchedulesForItemsStillInTheQueue() {
        for (state in listOf("QUEUED", "WAITING", "PAUSED")) {
            assertEquals(300L, scheduledTransferStart(state, 300, 100))
            assertNull(scheduledTransferStart(state, 100, 100))
            assertNull(scheduledTransferStart(state, 0, 100))
        }
        for (state in listOf("ERROR", "CORRUPT", "COMPLETE", "CANCELLED", "DOWNLOADING", "VERIFYING", "SAVING")) {
            assertNull(scheduledTransferStart(state, 300, 100))
        }
    }

    @Test fun protectsPriorAutomaticRetryDeadlinesWithoutBlockingOrdinaryErrors() {
        assertEquals(300L, transferRetryGuardUntil("PAUSED", 300L, -1))
        assertEquals(300L, transferRetryGuardUntil("ERROR", 300L, 429))
        assertEquals(300L, transferRetryGuardUntil("ERROR", 300L, 503))
        assertEquals(0L, transferRetryGuardUntil("ERROR", 300L, 404))
        assertEquals(0L, transferRetryGuardUntil("QUEUED", 300L, 429))
        assertEquals(0L, transferRetryGuardUntil("PAUSED", -300L, -1))
    }

    @Test fun speedExcludesOldMeasurementsAndCannotWrap() {
        assertEquals(8L, addTransferSpeed(8, "PAUSED", 10))
        assertEquals(8L, addTransferSpeed(8, "DOWNLOADING", -1))
        assertEquals(18L, addTransferSpeed(8, "DOWNLOADING", 10))
        assertEquals(Long.MAX_VALUE, addTransferSpeed(Long.MAX_VALUE - 1, "DOWNLOADING", 10))
    }

    @Test fun pausingDoesNotRestartSavingOrWakeTheWorker() = runBlocking {
        val states = mutableMapOf("active" to "DOWNLOADING", "wait" to "WAITING", "saving" to "SAVING",
            "complete" to "COMPLETE")
        val calls = mutableListOf<String>()
        val result = applyTransferQueueAction(listOf("active", "wait", "saving", "complete", "missing", "active"),
            TransferQueueAction.PAUSE, states::get, { id, command ->
                assertEquals("pause", command)
                calls += id
                states[id] = "PAUSED"
            }, { error("Pause must not schedule another worker") })
        assertEquals(listOf("active", "wait"), calls)
        assertEquals(2, result.changed)
        assertEquals(3, result.skipped)
        assertEquals(0, result.failed)
        assertFalse(result.schedulingAttempted)
        assertFalse(result.schedulingFailed)
    }

    @Test fun schedulesOnceAfterSuccessfulChangesAndReportsPartialFailure() = runBlocking {
        val states = mutableMapOf("first" to "ERROR", "second" to "ERROR", "third" to "ERROR",
            "stalled" to "ERROR", "future" to "WAITING", "integrity" to "CORRUPT", "paused" to "PAUSED")
        var wakes = 0
        val result = applyTransferQueueAction(states.keys.toList(), TransferQueueAction.RETRY, states::get,
            { id, command ->
                assertEquals("resume", command)
                when (id) {
                    "third" -> error("Simulated store failure")
                    "stalled" -> Unit
                    else -> states[id] = if (id == "first") "QUEUED" else "DOWNLOADING"
                }
            }, { wakes++ })
        assertEquals(1, wakes)
        assertEquals(2, result.changed)
        assertEquals(4, result.skipped)
        assertEquals(1, result.failed)
        assertTrue(result.schedulingAttempted)
        assertEquals("WAITING", states["future"])
        assertEquals("CORRUPT", states["integrity"])
    }

    @Test fun schedulingFailureDoesNotClaimThePersistedControlFailed() = runBlocking {
        var state = "PAUSED"
        val result = applyTransferQueueAction(listOf("id"), TransferQueueAction.RESUME, { state },
            { _, _ -> state = "QUEUED" }, { error("Schedule unavailable") })
        assertEquals("QUEUED", state)
        assertEquals(1, result.changed)
        assertEquals(0, result.failed)
        assertTrue(result.schedulingFailed)
    }

    @Test fun schedulesWhenWriteReturnedButReadBackFailed() = runBlocking {
        var issued = false
        var wakes = 0
        val result = applyTransferQueueAction(listOf("id"), TransferQueueAction.RESUME,
            { if (issued) error("Cannot confirm transition") else "PAUSED" },
            { _, _ -> issued = true }, { wakes++ })
        assertEquals(1, wakes)
        assertEquals(0, result.changed)
        assertEquals(1, result.failed)
        assertTrue(result.schedulingAttempted)
    }
}
