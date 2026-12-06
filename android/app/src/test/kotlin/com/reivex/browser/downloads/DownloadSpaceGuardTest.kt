package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadSpaceGuardTest {
    @Test fun dynamicLowSpaceIsDetectedAfterInitialSuccessAndIsAStorageFailure() {
        var time = 0L
        var free = 400L
        var probes = 0
        val guard = DownloadSpaceGuard({ time }, { probes++; free }, reserveBytes = 20)
        guard.preflight(300)
        repeat(3) { guard.beforeWrite(8) }
        assertEquals(1, probes)
        time += 2000
        free = 21
        val error = assertThrows(DownloadStorageFailure::class.java) { guard.beforeWrite(2) }
        assertTrue(isConfirmedStorageCapacityFailure(error))
        assertTrue(isDownloadStorageFailure(error, DownloadFailureMessage.Phase.TRANSFER))
        assertEquals(2, probes)
    }

    @Test fun unknownLengthStillReservesLocalSpaceAndUnknownProviderIsNotEstimated() {
        val guard = DownloadSpaceGuard({ 0L }, { 20 }, reserveBytes = 20)
        guard.preflight(0)
        assertThrows(DownloadStorageFailure::class.java) { guard.beforeWrite(1) }

        val unreported = DownloadSpaceGuard({ 0L }, { null }, reserveBytes = 20)
        unreported.preflight(Long.MAX_VALUE)
        unreported.beforeWrite(Int.MAX_VALUE)
        assertFalse(isConfirmedStorageCapacityFailure(DownloadStorageFailure(IllegalArgumentException("unsupported"))))
        assertTrue(isConfirmedStorageCapacityFailure(DownloadStorageFailure(java.io.IOException("ENOSPC"))))
    }
}
