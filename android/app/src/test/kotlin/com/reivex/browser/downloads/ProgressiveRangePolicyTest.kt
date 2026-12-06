package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressiveRangePolicyTest {
    @Test fun playbackDoesNotCreateAnExtraRangePlanOrIdleConnectionSlot() {
        assertTrue(ProgressiveRangePolicy.shouldPrioritize(true, true, 4, true, false))
        assertFalse(ProgressiveRangePolicy.shouldPrioritize(true, true, 1, false, false))
        assertFalse(ProgressiveRangePolicy.shouldPrioritize(true, true, 4, false, false))
        assertFalse(ProgressiveRangePolicy.shouldPrioritize(true, false, 4, true, false))
        assertFalse(ProgressiveRangePolicy.shouldPrioritize(true, true, 4, true, true))
    }

    @Test fun permitsUrgentRangesOnlyWithStrongStableIdentityAndIdentityRepresentation() {
        val initial = DownloadHttp.Range(0L, 99L, 100L)
        assertTrue(ProgressiveRangePolicy.canPrioritize(
            206, null, initial, 100L, 100L, "\"fixture-v1\"", "identity", false,
        ))
        assertFalse(ProgressiveRangePolicy.canPrioritize(
            206, null, initial, 100L, 100L, "W/\"fixture-v1\"", "identity", false,
        ))
        assertFalse(ProgressiveRangePolicy.canPrioritize(
            206, null, initial, 100L, 100L, null, "identity", false,
        ))
        assertFalse(ProgressiveRangePolicy.canPrioritize(
            206, null, initial, 100L, 100L, "\"fixture-v1\"", "gzip", false,
        ))
        assertFalse(ProgressiveRangePolicy.canPrioritize(
            206, null, DownloadHttp.Range(1L, 99L, 100L), 100L, 99L, "\"fixture-v1\"", "identity", false,
        ))
        assertFalse(ProgressiveRangePolicy.canPrioritize(
            200, "bytes", null, 100L, 100L, "\"fixture-v1\"", "identity", true,
        ))
    }
}
