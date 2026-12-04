package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadQueueDeadlineTest {
    @Test fun nextWakeUsesTheLatestQueueRetryAndServerDeadline() {
        assertEquals(60_000L,downloadQueueDeadlineAt(15_000L,30_000L,60_000L))
        assertEquals(45_000L,downloadQueueDeadlineAt(0L,45_000L,0L))
        assertEquals(20_000L,downloadQueueDeadlineAt(20_000L,0L,0L))
        assertEquals(0L,downloadQueueDeadlineAt(-1L,-10L,-5L))
    }
}
