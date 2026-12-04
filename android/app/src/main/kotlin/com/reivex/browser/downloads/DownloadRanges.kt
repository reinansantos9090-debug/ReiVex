package com.reivex.browser.downloads

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Shares the existing 250 ms pause-state polling cadence across active HTTP parts. */
internal class DownloadStatePoller(
    private val checkState: () -> Boolean,
    private val elapsedMillis: () -> Long,
    private val intervalMillis: Long = 250L,
) {
    init { require(intervalMillis > 0) }

    @Volatile private var lastCheckAt = Long.MIN_VALUE
    @Volatile private var lastValue = true

    fun isDownloading(): Boolean {
        val now = elapsedMillis()
        if (needsRefresh(now, lastCheckAt)) synchronized(this) {
            val checkedAt = elapsedMillis()
            if (needsRefresh(checkedAt, lastCheckAt)) {
                lastValue = checkState()
                lastCheckAt = checkedAt
            }
        }
        return lastValue
    }

    private fun needsRefresh(now: Long, checkedAt: Long): Boolean =
        checkedAt == Long.MIN_VALUE || (now >= checkedAt && now - checkedAt >= intervalMillis)
}

/** Small parallel waves, committed in order: the player's available prefix is always contiguous. */
internal object DownloadRanges {
    suspend fun receive(
        context: android.content.Context,
        store: DownloadStore,
        id: String,
        url: String,
        headers: Map<String, String>,
        target: DownloadTransferFile,
        start: Long,
        total: Long,
        validator: String,
        connections: Int,
        limiter: DownloadChunkPacer,
        expectedResource: String? = null,
        partPreference: String = "1",
        preallocate: Boolean = false,
        rolling: Boolean = false,
        useOkHttp: Boolean = false,
        redirectCookieProvider: DownloadCookieProvider? = null,
        browserProfileBound: Boolean = false,
    ): Boolean = target.open().use { out ->
        out.setLength(start)
        if (preallocate) runCatching { out.setLength(total) }
        out.seek(start)
        val statePoller = DownloadStatePoller(
            checkState = { store.get(id)?.state == "DOWNLOADING" },
            elapsedMillis = android.os.SystemClock::elapsedRealtime,
        )
        val transfer = Transfer(
            url, headers, start, total, validator, limiter, expectedResource,
            redirectCookieProvider = effectiveDownloadCookieProvider(redirectCookieProvider, browserProfileBound),
            useOkHttp = useOkHttp,
            browserProfileBound = browserProfileBound,
            isDownloading = statePoller::isDownloading,
            isDownloadingStrict = { store.get(id)?.state == "DOWNLOADING" },
            write = { out.write(it) },
            sync = out::sync,
            publish = { position, bytes, time ->
                val speed = bytes * 1000 / (android.os.SystemClock.elapsedRealtime() - time).coerceAtLeast(1)
                store.mutate(id) { it.put("bytes", position).put("speed", speed) }
                DownloadCaptureGuard.probe(context, store, id, target.readUri(), position)
            },
        )
        val wave: (Long) -> List<LongRange> = { position ->
            downloadSegmentWave(position, total, connections, partPreference, limiter.rateLimited)
        }
        if (rolling) receiveRolling(transfer, android.os.SystemClock::elapsedRealtime, connections, wave)
        else receive(transfer, android.os.SystemClock::elapsedRealtime, wave)
    }

    internal suspend fun receive(
        transfer: Transfer,
        elapsedMillis: () -> Long,
        wave: (Long) -> List<LongRange>,
    ): Boolean = coroutineScope {
        while (transfer.position < transfer.total) {
            ensureActive()
            if (!transfer.isDownloadingNow()) return@coroutineScope false
            val time = elapsedMillis()
            val values = wave(transfer.position).map { range ->
                async(Dispatchers.IO) { transfer.read(range) }
            }.awaitAll()
            if (!transfer.commit(values, time)) return@coroutineScope false
        }
        true
    }

    /** Starts a queued range as soon as a committed slot is free, without exceeding the wave budget. */
    internal suspend fun receiveRolling(
        transfer: Transfer, elapsedMillis: () -> Long, connections: Int, wave: (Long) -> List<LongRange>,
    ): Boolean = coroutineScope {
        val pending = ArrayDeque<Deferred<Part>>()
        val max = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
        var next = transfer.position
        fun fill(): Boolean {
            if (!transfer.isDownloadingNow()) return false
            while (next < transfer.total && pending.size < max) {
                val range = wave(next).first()
                next = range.last + 1
                pending.addLast(async(Dispatchers.IO) { transfer.read(range) })
            }
            return true
        }
        try {
            if (!fill()) return@coroutineScope false
            while (pending.isNotEmpty()) {
                ensureActive()
                if (!transfer.isDownloading()) return@coroutineScope false
                val began = elapsedMillis()
                val parts = mutableListOf(pending.removeFirst().await())
                while (pending.firstOrNull()?.isCompleted == true) parts += pending.removeFirst().await()
                if (!transfer.commit(parts, began)) return@coroutineScope false
                if (transfer.position < transfer.total && !fill()) return@coroutineScope false
            }
            transfer.position == transfer.total
        } finally { pending.forEach { it.cancel() } }
    }

    /** Common transport and checkpoint boundary for the wave receiver and its JVM experiments. */
    internal class Transfer(
        private val url: String,
        private val headers: Map<String, String>,
        start: Long,
        val total: Long,
        private val validator: String,
        private val limiter: DownloadChunkPacer,
        private val expectedResource: String?,
        private val redirectCookieProvider: ((String) -> String?)? = null,
        val isDownloading: () -> Boolean,
        private val write: (ByteArray) -> Unit,
        private val sync: () -> Unit,
        private val publish: (position: Long, bytes: Long, time: Long) -> Unit,
        private val isDownloadingStrict: () -> Boolean = isDownloading,
        private val useOkHttp: Boolean = false,
        private val browserProfileBound: Boolean = false,
    ) {
        var position = start
            private set

        fun isDownloadingNow(): Boolean = isDownloadingStrict()

        suspend fun read(range: LongRange): Part {
            currentCoroutineContext().ensureActive()
            if (!isDownloading()) throw Paused()
            val offset = range.first
            val end = range.last
            val connection = DownloadHttp.connect(
                url, headers, offset, validator, end, allowMediaHttpDowngrade = true,
                redirectCookieProvider = redirectCookieProvider, useOkHttp = useOkHttp,
                browserProfileBound = browserProfileBound,
            )
            try {
                val status = connection.responseCode
                if (status in setOf(401, 403, 404, 410)) throw Refused(status)
                if (status in setOf(408, 425, 429) || status >= 500)
                    throw DownloadRetryableHttpFailure(status, connection.getHeaderField("Retry-After"))
                if (expectedResource != null && connection.url.toString() != expectedResource)
                    throw IOException("Destino da faixa mudou")
                val responseRange = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                if (status != 206 || responseRange?.start != offset || responseRange.end != end ||
                    responseRange.total != total || connection.getHeaderField("ETag") != validator
                ) throw IOException("Servidor não confirmou as faixas paralelas")
                if (connection.getHeaderField("Content-Encoding")?.let { it != "identity" } == true)
                    throw IOException("Representação comprimida")

                val bytes = ByteArray((end - offset + 1).toInt())
                var read = 0
                connection.inputStream.use { input ->
                    while (read < bytes.size) {
                        currentCoroutineContext().ensureActive()
                        if (!isDownloading()) throw Paused()
                        val count = input.read(bytes, read, limiter.readSize(bytes.size - read))
                        if (count < 0) throw IOException("Faixa incompleta")
                        limiter.consume(count)
                        read += count
                    }
                    if (input.read() != -1) throw IOException("Faixa maior que o esperado")
                }
                return Part(offset, bytes)
            } finally {
                connection.disconnect()
            }
        }

        suspend fun commit(parts: List<Part>, time: Long): Boolean {
            currentCoroutineContext().ensureActive()
            if (!isDownloadingNow()) return false
            var end = position
            for (part in parts) {
                check(part.offset == end)
                write(part.bytes)
                end += part.bytes.size
            }
            sync()
            val beginning = position
            position = end
            publish(end, end - beginning, time)
            return true
        }
    }

    internal class Part(val offset: Long, val bytes: ByteArray)
    class Paused : IOException()
    class Refused(val status: Int) : IOException()
}
