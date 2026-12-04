package com.reivex.browser.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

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
    ): Boolean = target.open().use { out ->
        out.setLength(start)
        out.seek(start)
        val transfer = Transfer(
            url, headers, start, total, validator, limiter, expectedResource,
            redirectCookieProvider = DownloadSessionHeaders::cookieForTarget,
            isDownloading = { store.get(id)?.state == "DOWNLOADING" },
            write = { out.write(it) },
            sync = out::sync,
            publish = { position, bytes, time ->
                val speed = bytes * 1000 / (android.os.SystemClock.elapsedRealtime() - time).coerceAtLeast(1)
                store.mutate(id) { it.put("bytes", position).put("speed", speed) }
                DownloadCaptureGuard.probe(context, store, id, target.readUri(), position)
            },
        )
        receive(transfer, android.os.SystemClock::elapsedRealtime) { position ->
            downloadSegmentWave(position, total, connections, partPreference, limiter.rateLimited)
        }
    }

    internal suspend fun receive(
        transfer: Transfer,
        elapsedMillis: () -> Long,
        wave: (Long) -> List<LongRange>,
    ): Boolean = coroutineScope {
        while (transfer.position < transfer.total) {
            ensureActive()
            if (!transfer.isDownloading()) return@coroutineScope false
            val time = elapsedMillis()
            val values = wave(transfer.position).map { range ->
                async(Dispatchers.IO) { transfer.read(range) }
            }.awaitAll()
            if (!transfer.commit(values, time)) return@coroutineScope false
        }
        true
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
    ) {
        var position = start
            private set

        suspend fun read(range: LongRange): Part {
            val offset = range.first
            val end = range.last
            val connection = DownloadHttp.connect(
                url, headers, offset, validator, end, allowMediaHttpDowngrade = true,
                redirectCookieProvider = redirectCookieProvider,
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
            if (!isDownloading()) return false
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
