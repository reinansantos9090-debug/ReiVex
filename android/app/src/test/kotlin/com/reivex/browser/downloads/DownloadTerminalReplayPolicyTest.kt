package com.reivex.browser.downloads

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTerminalReplayPolicyTest {
    private val policy = DownloadTerminalReplayPolicy
    private val initial = DownloadTerminalReplayPolicy.Slot()
    private val taskId = "29a9590f-31d4-4b73-af37-1abc6fa9b40a"

    @Test fun historicalCompletionOrErrorDoesNotCreateAnAlert() {
        for (terminal in listOf("COMPLETE", "ERROR")) {
            assertNull(policy.pendingEvent(taskId, terminal, null))
            assertNull(policy.pendingEvent(taskId, terminal, initial))
            assertEquals(initial, policy.recordTransition(initial, terminal, terminal))
            assertEquals(initial, policy.recordTransition(initial, "QUEUED", terminal, engineResultCommit = true))
            assertEquals(initial, policy.recordTransition(initial, "SAVING", terminal))
        }
    }

    @Test fun authoritativeFastCompletionDoesNotNeedAProgressSampleOrWallClock() {
        val finished = policy.recordTransition(initial, "SAVING", "COMPLETE", engineResultCommit = true)
        val fresh = checkNotNull(policy.pendingEvent(taskId, "COMPLETE", finished))
        assertEquals(1L, fresh.revision)
        assertEquals(DownloadTerminalReplayPolicy.Outcome.SUCCESS, fresh.outcome)
        val claim = checkNotNull(policy.planConsumption(fresh, taskId, "COMPLETE", finished, true))
        assertTrue(claim.alertAfterCommit)
        assertNull(policy.pendingEvent(taskId, "COMPLETE", claim.slotToCommit))
        assertEquals(claim.slotToCommit, policy.recordTransition(claim.slotToCommit, "COMPLETE", "COMPLETE"))
    }

    @Test fun interimFailuresAndCancelledOrCorruptRowsDoNotCreateTerminalAlerts() {
        for (next in listOf("WAITING", "PAUSED", "CANCELLED", "CORRUPT", "VERIFYING", "SAVING")) {
            val slot = policy.recordTransition(initial, "DOWNLOADING", next)
            assertEquals(initial, slot)
            assertNull(policy.pendingEvent(taskId, next, slot))
        }
        for (previous in listOf("DOWNLOADING", "VERIFYING", "SAVING")) {
            val terminal = policy.recordTransition(initial, previous, "ERROR", engineResultCommit = true)
            assertEquals(DownloadTerminalReplayPolicy.Outcome.FAILURE,
                policy.pendingEvent(taskId, "ERROR", terminal)?.outcome)
        }
    }

    @Test fun resumeAndNewFailureNeverReuseAnOldEventEvenWithSameTransferGeneration() {
        val failed = policy.recordTransition(initial, "DOWNLOADING", "ERROR", engineResultCommit = true)
        val old = checkNotNull(policy.pendingEvent(taskId, "ERROR", failed))
        val resumed = policy.recordTransition(failed, "ERROR", "QUEUED")
        assertEquals(1L, resumed.revision)
        assertNull(policy.planConsumption(old, taskId, "QUEUED", resumed, true))
        val failedAgain = policy.recordTransition(resumed, "DOWNLOADING", "ERROR", engineResultCommit = true)
        val fresh = checkNotNull(policy.pendingEvent(taskId, "ERROR", failedAgain))
        assertEquals(2L, fresh.revision)
        assertNull(policy.planConsumption(old, taskId, "ERROR", failedAgain, true))
        assertTrue(checkNotNull(policy.planConsumption(fresh, taskId, "ERROR", failedAgain, true)).alertAfterCommit)
    }

    @Test fun permissionOrChannelSuppressionConsumesWithoutReplayingWhenReenabled() {
        val slot = policy.recordTransition(initial, "DOWNLOADING", "ERROR", engineResultCommit = true)
        val event = checkNotNull(policy.pendingEvent(taskId, "ERROR", slot))
        val silent = checkNotNull(policy.planConsumption(event, taskId, "ERROR", slot, false))
        assertFalse(silent.alertAfterCommit)
        assertNull(policy.planConsumption(event, taskId, "ERROR", silent.slotToCommit, true))
    }

    @Test fun winningCommittedClaimSurvivesRestartEvenWhenAndroidWasNeverCalled() {
        val slot = policy.recordTransition(initial, "SAVING", "COMPLETE", engineResultCommit = true)
        val event = checkNotNull(policy.pendingEvent(taskId, "COMPLETE", slot))
        // Model the exact persisted value, not the old in-process draft object.
        val durableRevision = checkNotNull(policy.planConsumption(event, taskId, "COMPLETE", slot, true))
            .slotToCommit.revision
        val restored = DownloadTerminalReplayPolicy.Slot(durableRevision)
        assertNull(policy.pendingEvent(taskId, "COMPLETE", restored))
        assertNull(policy.planConsumption(event, taskId, "COMPLETE", restored, true))
    }

    @Test fun twoPublishersSharingASerializedDurableSlotOnlyClaimOnce() {
        val lock = Any()
        var stored = policy.recordTransition(initial, "SAVING", "COMPLETE", engineResultCommit = true)
        val event = checkNotNull(policy.pendingEvent(taskId, "COMPLETE", stored))
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val attempts = List(2) {
                pool.submit(Callable {
                    check(start.await(2, SECONDS))
                    synchronized(lock) {
                        val plan = policy.planConsumption(event, taskId, "COMPLETE", stored, true)
                        if (plan != null) stored = plan.slotToCommit
                        // The lock models a serialized transaction shared by the publishers.
                        plan?.alertAfterCommit == true
                    }
                })
            }
            start.countDown()
            assertEquals(1, attempts.count { it.get(2, SECONDS) })
            assertNull(policy.pendingEvent(taskId, "COMPLETE", stored))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun staleStateOtherTaskAndCounterOverflowFailClosed() {
        val slot = policy.recordTransition(initial, "SAVING", "COMPLETE", engineResultCommit = true)
        val event = checkNotNull(policy.pendingEvent(taskId, "COMPLETE", slot))
        val other = "29a9590f-31d4-4b73-af37-1abc6fa9b40b"
        assertNull(policy.planConsumption(event, other, "COMPLETE", slot, true))
        assertNull(policy.planConsumption(event, taskId, "ERROR", slot, true))
        assertNull(policy.pendingEvent("not-an-id", "COMPLETE", slot))
        val last = DownloadTerminalReplayPolicy.Slot(Long.MAX_VALUE)
        assertEquals(last, policy.recordTransition(last, "SAVING", "COMPLETE", engineResultCommit = true))
        assertNull(policy.pendingEvent(taskId, "COMPLETE", last))
    }
}
