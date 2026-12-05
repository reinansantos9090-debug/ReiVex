package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadSegmentDetailsPolicyTest {
    private fun snapshot(
        total: Long? = 1_000,
        generation: Long = 4,
        ranges: List<DownloadSegmentDetailsPolicy.ByteRange>? = listOf(
            DownloadSegmentDetailsPolicy.ByteRange(0, 100),
            DownloadSegmentDetailsPolicy.ByteRange(200, 300),
        ),
        rangeGeneration: Long? = generation,
        observedBytes: Long? = 300,
        bytesGeneration: Long? = generation,
        speed: Long? = 50,
        rateGeneration: Long? = generation,
        planned: Int? = 4,
        measured: Int? = null,
        measuredGeneration: Long? = null,
    ) = DownloadSegmentDetailsPolicy.Snapshot(
        currentGeneration = generation,
        metadataGeneration = generation,
        totalBytes = total,
        observedBytes = observedBytes,
        observedBytesGeneration = bytesGeneration,
        observedBytesPerSecond = speed,
        observedRateGeneration = rateGeneration,
        committedRanges = ranges,
        rangesGeneration = rangeGeneration,
        plannedConnections = planned,
        measuredConnections = measured,
        measuredConnectionsGeneration = measuredGeneration,
    )

    @Test fun projectsCommittedRangesAndObservedMetricsFromMatchingGeneration() {
        val details = DownloadSegmentDetailsPolicy.project(snapshot(measured = 2, measuredGeneration = 4))
        assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.AVAILABLE, details.rangeAvailability)
        assertEquals(200L, details.committedRangeBytes)
        assertEquals(300L, details.observedBytes)
        assertEquals(50L, details.observedBytesPerSecond)
        assertEquals(4, details.plannedConnections)
        assertEquals(2, details.currentConnections)
    }

    @Test fun missingOrStaleMetadataDoesNotInventRangesOrMeasurements() {
        val noRanges = DownloadSegmentDetailsPolicy.project(snapshot(ranges = null))
        assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.UNAVAILABLE, noRanges.rangeAvailability)
        assertNull(noRanges.committedRanges)
        assertNull(noRanges.committedRangeBytes)

        val stale = DownloadSegmentDetailsPolicy.project(snapshot(rangeGeneration = 3, bytesGeneration = 3,
            rateGeneration = 3, measured = 1, measuredGeneration = 3))
        assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.UNAVAILABLE, stale.rangeAvailability)
        assertNull(stale.observedBytes)
        assertNull(stale.observedBytesPerSecond)
        assertNull(stale.currentConnections)
        assertEquals(4, stale.plannedConnections)
    }

    @Test fun malformedOverlappingOrOutOfBoundsRangesAreNeverAggregated() {
        val overlap = listOf(DownloadSegmentDetailsPolicy.ByteRange(0, 250),
            DownloadSegmentDetailsPolicy.ByteRange(200, 400))
        val outOfBounds = listOf(DownloadSegmentDetailsPolicy.ByteRange(0, 1_001))
        for (ranges in listOf(overlap, outOfBounds,
            listOf(DownloadSegmentDetailsPolicy.ByteRange(-1, 5)),
            listOf(DownloadSegmentDetailsPolicy.ByteRange(10, 10)))) {
            val result = DownloadSegmentDetailsPolicy.project(snapshot(ranges = ranges))
            assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.INVALID, result.rangeAvailability)
            assertNull(result.committedRanges)
            assertNull(result.committedRangeBytes)
        }
    }

    @Test fun excessiveRangesAreRejectedAndValidLargeSetIsDisplayCapped() {
        val tooMany = List(DownloadSegmentDetailsPolicy.MAX_INPUT_RANGES + 1) {
            DownloadSegmentDetailsPolicy.ByteRange(it * 2L, it * 2L + 1L)
        }
        assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.INVALID,
            DownloadSegmentDetailsPolicy.project(snapshot(total = 10_000, ranges = tooMany)).rangeAvailability)

        val many = List(DownloadSegmentDetailsPolicy.MAX_DISPLAY_RANGES + 5) {
            DownloadSegmentDetailsPolicy.ByteRange(it * 2L, it * 2L + 1L)
        }
        val result = DownloadSegmentDetailsPolicy.project(snapshot(total = 10_000, ranges = many))
        assertEquals(DownloadSegmentDetailsPolicy.RangeAvailability.TRUNCATED, result.rangeAvailability)
        assertEquals(DownloadSegmentDetailsPolicy.MAX_DISPLAY_RANGES, result.committedRanges?.size)
        assertEquals(5, result.omittedRangeCount)
        assertEquals(DownloadSegmentDetailsPolicy.MAX_DISPLAY_RANGES + 5L, result.committedRangeBytes)
    }

    @Test fun invalidCountsAndGenerationMismatchesStayUnavailable() {
        val result = DownloadSegmentDetailsPolicy.project(snapshot(
            observedBytes = 2_000, speed = -1, planned = 99, measured = 33, measuredGeneration = 3,
        ))
        assertNull(result.observedBytes)
        assertNull(result.observedBytesPerSecond)
        assertNull(result.plannedConnections)
        assertNull(result.currentConnections)
    }

    @Test fun plannedCountDoesNotMasqueradeAsMeasuredCount() {
        val result = DownloadSegmentDetailsPolicy.project(snapshot(planned = 8))
        assertEquals(8, result.plannedConnections)
        assertNull(result.currentConnections)
    }
}
