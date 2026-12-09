package com.reivex.browser.widgets

import com.reivex.browser.widgets.DownloadWidgetPolicy.Transfer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadWidgetPolicyTest {
    @Test fun aggregatesOnlyActiveAndWaitingRowsAndUsesByteWeighting() {
        val rows = sequenceOf(
            Transfer("DOWNLOADING", 3, 5),
            Transfer("DOWNLOADING", 50, 100),
            Transfer("WAITING", 999, 1000),
            Transfer("QUEUED", 0, null),
            Transfer("PAUSED", 1, 1),
            Transfer("COMPLETE", 1000, 1000),
            Transfer("ERROR", 0, 1),
            Transfer("CANCELLED", 42, 43),
        )
        assertEquals(DownloadWidgetSnapshot(2, 2, 50, false), DownloadWidgetPolicy.summarize(rows))
    }

    @Test fun finishingKeepsActiveCountButDoesNotPromiseCompletionOrTheFinalSize() {
        val rows = sequenceOf(Transfer("SAVING", 0, 0), Transfer("VERIFYING", 250, 250), Transfer("DOWNLOADING", 50, 100))
        assertEquals(DownloadWidgetSnapshot(3, 0, null, true), DownloadWidgetPolicy.summarize(rows))
    }

    @Test fun unknownAdaptiveOrInconsistentLengthsPreventAnyAggregateEstimate() {
        val unavailable = listOf(
            Transfer("DOWNLOADING", 42, null),
            Transfer("DOWNLOADING", 42, -1),
            Transfer("DOWNLOADING", 42, 0),
            Transfer("DOWNLOADING", 42, 40),
            Transfer("DOWNLOADING", -1, 100),
            Transfer("DOWNLOADING", null, 100),
            Transfer("DOWNLOADING", 42, 100, adaptiveStream = true),
        )
        unavailable.forEach { candidate ->
            val rows = sequenceOf(Transfer("DOWNLOADING", 30, 50), candidate, Transfer("DOWNLOADING", 30, 50))
            assertNull(DownloadWidgetPolicy.summarize(rows).bytePercent)
        }
    }

    @Test fun doesNotOverflowOrRoundUnreceivedBytesUpToComplete() {
        val almostFull = sequenceOf(Transfer("DOWNLOADING", Long.MAX_VALUE, Long.MAX_VALUE),
            Transfer("DOWNLOADING", Long.MAX_VALUE - 1, Long.MAX_VALUE))
        assertEquals(99, DownloadWidgetPolicy.summarize(almostFull).bytePercent)
        val full = sequenceOf(Transfer("DOWNLOADING", Long.MAX_VALUE, Long.MAX_VALUE),
            Transfer("DOWNLOADING", Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(100, DownloadWidgetPolicy.summarize(full).bytePercent)
        assertEquals(0, DownloadWidgetPolicy.summarize(sequenceOf(Transfer("DOWNLOADING", 0, 100))).bytePercent)
    }

    @Test fun onlyPercentageCanBeThrottledAndTerminalStatesPublishImmediately() {
        val current = DownloadWidgetSnapshot(1, 0, 20, false)
        val progressing = current.copy(bytePercent = 22)
        assertFalse(DownloadWidgetPolicy.shouldPublish(current, progressing, 100, 4_099))
        assertTrue(DownloadWidgetPolicy.shouldPublish(current, progressing, 100, 4_100))
        assertFalse(DownloadWidgetPolicy.shouldPublish(current, current, 100, 9_000))
        assertTrue(DownloadWidgetPolicy.shouldPublish(current, current.copy(bytePercent = null), 100, 101))
        assertTrue(DownloadWidgetPolicy.shouldPublish(current, DownloadWidgetSnapshot(0, 0, null, false), 100, 101))
        assertTrue(DownloadWidgetPolicy.shouldPublish(current, current.copy(waiting = 1), 100, 101))
        assertTrue(DownloadWidgetPolicy.shouldPublish(current, current.copy(finishing = true), 100, 101))
    }
}
