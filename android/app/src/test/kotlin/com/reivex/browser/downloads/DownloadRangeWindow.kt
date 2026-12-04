package com.reivex.browser.downloads

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select

/** Experimental scheduler. The Android entry point still uses waves. */
internal suspend fun receiveDownloadRangeWindow(
    transfer: DownloadRanges.Transfer,
    partBytes: Long,
    connections: Int,
    budgetBytes: Long,
    elapsedMillis: () -> Long,
): Boolean = coroutineScope {
    require(partBytes in 1..Int.MAX_VALUE.toLong())
    require(connections in 1..16 && budgetBytes >= partBytes)

    val active = linkedMapOf<Long, Deferred<DownloadRanges.Part>>()
    val ready = mutableMapOf<Long, DownloadRanges.Part>()
    var next = transfer.position
    var checkpointTime = elapsedMillis()
    try {
        while (transfer.position < transfer.total) {
            ensureActive()
            if (!transfer.isDownloading()) return@coroutineScope false
            while (active.size < connections && next < transfer.total) {
                val bytes = minOf(partBytes, transfer.total - next)
                // Reservations include requests in flight and results waiting behind a hole.
                // Only a synchronized, published prefix releases their capacity.
                if (bytes > budgetBytes - (next - transfer.position)) break
                val offset = next
                next += bytes
                active[offset] = async(Dispatchers.IO) { transfer.read(offset until offset + bytes) }
            }

            check(active.isNotEmpty())
            val part = select {
                for (request in active.values) request.onAwait { it }
            }
            active.remove(part.offset)
            ready[part.offset] = part
            if (transfer.position in ready) {
                val prefix = buildList {
                    var end = transfer.position
                    while (true) {
                        val head = ready.remove(end) ?: break
                        add(head)
                        end += head.bytes.size
                    }
                }
                if (!transfer.commit(prefix, checkpointTime)) return@coroutineScope false
                checkpointTime = elapsedMillis()
            }
        }
    } finally {
        active.values.forEach { it.cancel() }
    }
    true
}
