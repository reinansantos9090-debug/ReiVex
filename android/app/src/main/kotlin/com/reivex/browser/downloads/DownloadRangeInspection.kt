package com.reivex.browser.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Optional view of validated HTTP range responses. No request attributes or byte buffers are retained. */
internal object DownloadRangeInspection {
    internal class Lease(val id: String, val generation: Long)
    internal class Reading(val lease: Lease, val range: DownloadSegmentDetailsPolicy.ByteRange)
    data class Sample(val lease: Lease, val active: List<Reading> = emptyList(), val observed: Boolean = false)

    private val state = MutableStateFlow<Sample?>(null)
    val samples = state.asStateFlow()

    fun open(id: String, generation: Long): Lease = Lease(id, generation).also { state.value = Sample(it) }

    fun close(lease: Lease) {
        state.update { sample -> if (sample?.lease === lease) null else sample }
    }

    fun begin(id: String, generation: Long, start: Long, endExclusive: Long): Reading? {
        val opened = state.value ?: return null
        if (opened.lease.id != id || opened.lease.generation != generation || start < 0 || start >= endExclusive) return null
        val reading = Reading(opened.lease, DownloadSegmentDetailsPolicy.ByteRange(start, endExclusive))
        while (true) {
            val value = state.value ?: return null
            if (value.lease !== reading.lease || value.active.size >= DownloadSegmentDetailsPolicy.MAX_CONNECTIONS) return null
            if (state.compareAndSet(value, value.copy(active = value.active + reading, observed = true))) return reading
        }
    }

    fun end(reading: Reading?) {
        if (reading == null) return
        state.update { sample ->
            if (sample == null || sample.lease !== reading.lease || reading !in sample.active) sample
            else sample.copy(active = sample.active - reading)
        }
    }
}
