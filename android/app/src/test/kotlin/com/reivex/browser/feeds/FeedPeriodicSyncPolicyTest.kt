package com.reivex.browser.feeds

import androidx.work.WorkInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPeriodicSyncPolicyTest {
    @Test fun restoreWhenEnabledWorkWasNeverCommittedOrIsTerminal() {
        assertTrue(shouldSchedulePeriodicFeedWork(true, emptyList()))
        assertTrue(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.CANCELLED)))
        assertTrue(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.SUCCEEDED)))
        assertTrue(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.FAILED)))
    }

    @Test fun preserveAnyLivePeriodicWorkAndRespectDisabledPreference() {
        assertFalse(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.ENQUEUED)))
        assertFalse(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.RUNNING)))
        assertFalse(shouldSchedulePeriodicFeedWork(true, listOf(WorkInfo.State.BLOCKED)))
        assertFalse(shouldSchedulePeriodicFeedWork(false, emptyList()))
    }
}
