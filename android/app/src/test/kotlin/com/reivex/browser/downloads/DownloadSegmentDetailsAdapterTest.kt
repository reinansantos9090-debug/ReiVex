package com.reivex.browser.downloads

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadSegmentDetailsAdapterTest {
    private fun item(state: String, speed: Long?) = DownloadItem(JSONObject()
        .put("id", "http-download")
        .put("generation", 4L)
        .put("state", state)
        .put("speed", speed)
        .put("bytes", 100L)
        .put("total", 1_000L))

    @Test fun speedIsUnavailableUntilMeasuredAgainAfterResume() {
        assertEquals(120L, downloadSegmentDetails(item("DOWNLOADING", 120L), 4, null).observedBytesPerSecond)
        assertNull(downloadSegmentDetails(item("PAUSED", 120L), 4, null).observedBytesPerSecond)
        assertNull(downloadSegmentDetails(item("QUEUED", 120L), 4, null).observedBytesPerSecond)
        assertNull(downloadSegmentDetails(item("DOWNLOADING", 0L), 4, null).observedBytesPerSecond)
        assertEquals(42L, downloadSegmentDetails(item("DOWNLOADING", 42L), 4, null).observedBytesPerSecond)
        assertNull(downloadSegmentDetails(item("COMPLETE", 42L), 4, null).observedBytesPerSecond)
        assertNull(downloadSegmentDetails(item("DOWNLOADING", null), 4, null).observedBytesPerSecond)
    }

    @Test fun onlyActiveTransfersExposeObservedRangeCounts() {
        val lease = DownloadRangeInspection.Lease("http-download", 4L)
        val reading = DownloadRangeInspection.Reading(lease, DownloadSegmentDetailsPolicy.ByteRange(100, 200))
        val measured = DownloadRangeInspection.Sample(lease, listOf(reading), observed = true)
        assertEquals(1, downloadSegmentDetails(item("DOWNLOADING", 120L), 4, measured).currentConnections)

        for (state in listOf("PAUSED", "QUEUED", "VERIFYING", "SAVING", "COMPLETE")) {
            val details = downloadSegmentDetails(item(state, 120L), 4, measured)
            assertNull(state, details.currentConnections)
            assertEquals(4, details.plannedConnections)
            assertEquals(100L, details.observedBytes)
        }

        val awaitingMeasurement = DownloadRangeInspection.Sample(lease)
        val measuredZero = measured.copy(active = emptyList())
        assertNull(downloadSegmentDetails(item("DOWNLOADING", 0L), 4, awaitingMeasurement).currentConnections)
        assertEquals(0, downloadSegmentDetails(item("DOWNLOADING", 42L), 4, measuredZero).currentConnections)
    }
}
