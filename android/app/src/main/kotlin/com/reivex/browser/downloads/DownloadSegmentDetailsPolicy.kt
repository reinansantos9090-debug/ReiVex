package com.reivex.browser.downloads

/** Read-only projection of already observed transfer metadata; it performs no IO or probing. */
internal object DownloadSegmentDetailsPolicy {
    const val MAX_DISPLAY_RANGES = 100
    const val MAX_INPUT_RANGES = 1_000
    const val MAX_CONNECTIONS = 32

    data class ByteRange(val start: Long, val endExclusive: Long)

    data class Snapshot(
        val currentGeneration: Long,
        val metadataGeneration: Long,
        val totalBytes: Long?,
        val observedBytes: Long?,
        val observedBytesGeneration: Long?,
        val observedBytesPerSecond: Long?,
        val observedRateGeneration: Long?,
        /** Committed/synced progressive ranges only; null means the engine has no range snapshot. */
        val committedRanges: List<ByteRange>?,
        val rangesGeneration: Long?,
        /** Configured plan, not a count of live network connections. */
        val plannedConnections: Int?,
        /** Supplied only by an engine source that really measures live connections. */
        val measuredConnections: Int? = null,
        val measuredConnectionsGeneration: Long? = null,
    )

    enum class RangeAvailability { UNAVAILABLE, INVALID, AVAILABLE, TRUNCATED }

    data class Details(
        val committedRanges: List<ByteRange>?,
        val rangeAvailability: RangeAvailability,
        val omittedRangeCount: Int,
        val committedRangeBytes: Long?,
        val observedBytes: Long?,
        val observedBytesPerSecond: Long?,
        val plannedConnections: Int?,
        val currentConnections: Int?,
    )

    fun project(snapshot: Snapshot): Details {
        val total = snapshot.totalBytes?.takeIf { it >= 0L }
        val rangeSnapshot = snapshot.committedRanges
        val rangeGenerationMatches = snapshot.metadataGeneration == snapshot.currentGeneration &&
            snapshot.rangesGeneration == snapshot.currentGeneration
        val validRanges = when {
            rangeSnapshot == null || !rangeGenerationMatches || total == null -> null
            else -> validateRanges(rangeSnapshot, total)
        }
        val availability = when {
            rangeSnapshot == null || !rangeGenerationMatches || total == null -> RangeAvailability.UNAVAILABLE
            validRanges == null -> RangeAvailability.INVALID
            validRanges.size > MAX_DISPLAY_RANGES -> RangeAvailability.TRUNCATED
            else -> RangeAvailability.AVAILABLE
        }
        val rangesValid = validRanges != null
        val safeRanges = validRanges.orEmpty()
        val bytesGenerationValid = snapshot.metadataGeneration == snapshot.currentGeneration &&
            snapshot.observedBytesGeneration == snapshot.currentGeneration
        val rateGenerationValid = snapshot.metadataGeneration == snapshot.currentGeneration &&
            snapshot.observedRateGeneration == snapshot.currentGeneration
        val measuredConnectionsValid = snapshot.metadataGeneration == snapshot.currentGeneration &&
            snapshot.measuredConnectionsGeneration == snapshot.currentGeneration
        return Details(
            committedRanges = if (rangesValid) safeRanges.take(MAX_DISPLAY_RANGES) else null,
            rangeAvailability = availability,
            omittedRangeCount = if (rangesValid) (safeRanges.size - MAX_DISPLAY_RANGES).coerceAtLeast(0) else 0,
            committedRangeBytes = if (rangesValid) safeRanges.sumOf { it.endExclusive - it.start } else null,
            observedBytes = snapshot.observedBytes?.takeIf {
                bytesGenerationValid && it >= 0L && (total == null || it <= total)
            },
            observedBytesPerSecond = snapshot.observedBytesPerSecond?.takeIf { rateGenerationValid && it >= 0L },
            plannedConnections = snapshot.plannedConnections?.takeIf { it in 1..MAX_CONNECTIONS },
            currentConnections = snapshot.measuredConnections?.takeIf {
                measuredConnectionsValid && it in 0..MAX_CONNECTIONS
            },
        )
    }

    private fun validateRanges(ranges: List<ByteRange>, total: Long): List<ByteRange>? {
        if (ranges.size > MAX_INPUT_RANGES) return null
        val ordered = ranges.sortedWith(compareBy<ByteRange> { it.start }.thenBy { it.endExclusive })
        var previousEnd = 0L
        for (range in ordered) {
            if (range.start < 0L || range.endExclusive <= range.start || range.endExclusive > total ||
                range.start < previousEnd) return null
            previousEnd = range.endExclusive
        }
        return ordered
    }
}
