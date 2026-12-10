package com.reivex.browser.downloads

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test

class DownloadAdvancedQueueWindowTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.DECEMBER, day, hour, minute)
    }.timeInMillis

    @Test fun oneShotUsesTheNextSelectedStartEvenWhileTheCurrentWindowIsOpen() {
        val window = DownloadQueueWindow(127, 8 * 60, 10 * 60)
        val once = window.oneShot(at(8, 9), utc)
        assertEquals(at(9, 8), once.oneShotStart)
        assertEquals(at(9, 10), once.oneShotEnd)
        assertFalse(once.allows(at(8, 9), utc))
        assertTrue(once.allows(at(9, 8), utc))
        assertFalse(once.allows(at(9, 10), utc))
        assertNull(once.nextAllowed(at(10, 8), utc))
    }

    @Test fun strictEndStopsTransfersButDoesNotChangeLegacyWindows() {
        val overnight = DownloadQueueWindow(127, 22 * 60, 2 * 60)
        val strict = overnight.copy(strictEnd = true)
        assertFalse(strict.shouldSuspendActive(at(9, 1), utc))
        assertTrue(strict.shouldSuspendActive(at(9, 2), utc))
        assertFalse(overnight.shouldSuspendActive(at(9, 2), utc))
        assertEquals(at(9, 2), strict.nextBoundary(at(9, 1), utc))
        assertEquals(at(9, 22), strict.nextBoundary(at(9, 2), utc))
    }

    @Test fun notificationSilenceOnlyAppliesInsideThisWindow() {
        val scheduled = DownloadQueueWindow(127, 8 * 60, 10 * 60, silent = true)
        assertTrue(scheduled.silencesNotifications(at(9, 8), utc))
        assertFalse(scheduled.silencesNotifications(at(9, 10), utc))
        assertFalse(scheduled.copy(silent = false).silencesNotifications(at(9, 8), utc))
    }

    @Test fun uniqueEndDoesNotRepeatAfterDeadline() {
        val once = DownloadQueueWindow(127, 22 * 60, 2 * 60, strictEnd = true).oneShot(at(8, 21), utc)
        assertEquals(at(8, 22), once.nextBoundary(at(8, 21), utc))
        assertEquals(at(9, 2), once.nextBoundary(at(9, 1), utc))
        assertNull(once.nextBoundary(at(9, 2), utc))
    }
    @Test fun strictWindowCancellationAndFinalizationAreMutuallyExclusive() {
        val gate = DownloadQueueFinalizationGate()
        var cancelled = false
        gate.begin("finished", ensureActive = {})
        gate.cancelPayload("finished") { cancelled = true }
        assertFalse(cancelled)
        gate.end("finished")
        gate.cancelPayload("finished") { cancelled = true }
        assertTrue(cancelled)
        assertThrows(IllegalStateException::class.java) {
            gate.begin("cancelled", ensureActive = { error("cancelled") })
        }
        cancelled = false
        gate.cancelPayload("cancelled") { cancelled = true }
        assertTrue(cancelled)
    }
}
