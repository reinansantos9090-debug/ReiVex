package com.reivex.browser.downloads

import java.io.FileNotFoundException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadFileHealthPolicyTest {
    @Test fun comparesOnlyCoherentRecordedCompletionSizes() {
        assertEquals(1_024L, DownloadFileHealthPolicy.recordedSize(1_024, 1_024, 100))
        assertNull(DownloadFileHealthPolicy.recordedSize(1_024, 1_024, null))
        assertNull(DownloadFileHealthPolicy.recordedSize(1_024, 1_024, 0))
        assertNull(DownloadFileHealthPolicy.recordedSize(1_024, 4_096, 100))
        assertNull(DownloadFileHealthPolicy.recordedSize(1_024, -1, 100))
        assertNull(DownloadFileHealthPolicy.recordedSize(0, 0, 100))
    }

    @Test fun smallerLargerAndTruncatedToZeroAreSizeChanges() {
        listOf(0L, 100L, 2_048L).forEach { current ->
            assertEquals(DownloadFileHealth.SIZE_CHANGED, DownloadFileHealthPolicy.compare(1_024, current))
        }
    }

    @Test fun equalSizesOnlyConfirmTheSize() {
        assertEquals(DownloadFileHealth.SAME_SIZE, DownloadFileHealthPolicy.compare(1_024, 1_024))
    }

    @Test fun absenceOfEitherSizeDoesNotReportAnAlteration() {
        assertEquals(DownloadFileHealth.SIZE_UNAVAILABLE, DownloadFileHealthPolicy.compare(null, 1_024))
        assertEquals(DownloadFileHealth.SIZE_UNAVAILABLE, DownloadFileHealthPolicy.compare(1_024, null))
        assertEquals(DownloadFileHealth.SIZE_UNAVAILABLE, DownloadFileHealthPolicy.compare(1_024, -1))
    }

    @Test fun providerNotFoundDoesNotConfirmDeletion() {
        assertEquals(DownloadFileHealth.INDETERMINATE, evaluateDownloadFileProbe { throw FileNotFoundException() })
    }

    @Test fun knownPermissionFailureIsReportedSeparately() {
        assertEquals(DownloadFileHealth.ACCESS_DENIED, evaluateDownloadFileProbe { throw SecurityException() })
    }

    @Test(expected = CancellationException::class)
    fun doesNotSwallowCancellation() {
        evaluateDownloadFileProbe { throw CancellationException() }
    }
}
