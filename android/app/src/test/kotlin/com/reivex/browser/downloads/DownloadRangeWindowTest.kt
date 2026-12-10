package com.reivex.browser.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class DownloadRangeWindowTest {
    @Test fun refillsWhileAnIntermediatePartIsSlowWithinBothLimits() = runBlocking {
        val initial = CountDownLatch(CONNECTIONS)
        val slow = CountDownLatch(1)
        val replacement = CountDownLatch(1)
        Sink().use { sink ->
            Loopback(payload(9 * TEST_PART + 13), TEST_PART, sink.checkpoint) { index ->
                if (index < CONNECTIONS) {
                    initial.countDown()
                    initial.awaitRequest()
                }
                if (index == 1) slow.awaitRequest()
                if (index == 4) replacement.countDown()
                Response.PARTIAL
            }.use { server ->
                val result = async { sink.receive(server, Strategy.WINDOW, CONNECTIONS) }
                try {
                    withContext(Dispatchers.IO) { replacement.awaitRequest() }
                    assertEquals(TEST_PART.toLong(), sink.checkpoint.get())
                    assertEquals(CONNECTIONS, server.peakRequests.get())
                } finally {
                    slow.countDown()
                }
                assertTrue(result.await())
                assertEquals(CONNECTIONS.toLong() * TEST_PART, server.peakReservations.get())
                assertEquals(10, server.requests.size)
                assertTrue(server.requests.all { it.validator == VALIDATOR })
                sink.assertComplete(server.data)
            }
        }
    }

    @Test fun smartDispatchKeepsWorkingBehindSlowFirstRangeWithoutPublishingAHole() = runBlocking {
        val releaseFirst = CountDownLatch(1)
        val extra = CountDownLatch(1)
        Sink().use { sink ->
            Loopback(payload(10 * TEST_PART + 11), TEST_PART, sink.checkpoint) { index ->
                if (index == 0) releaseFirst.awaitRequest()
                if (index == CONNECTIONS) extra.countDown()
                Response.PARTIAL
            }.use { server ->
                val result = async { sink.receive(server, Strategy.SMART, CONNECTIONS * 2) }
                try {
                    withContext(Dispatchers.IO) { extra.awaitRequest() }
                    assertEquals(0L, sink.checkpoint.get())
                } finally {
                    releaseFirst.countDown()
                }
                assertTrue(result.await())
                assertTrue(server.peakRequests.get() <= CONNECTIONS)
                assertTrue(server.peakReservations.get() <= 2L * CONNECTIONS * TEST_PART)
                assertEquals(server.requests.size, server.requests.map { it.offset }.distinct().size)
                sink.assertComplete(server.data)
            }
        }
    }

    @Test fun failedMiddleRangePreservesRetryAfterAndResumesFromSyncedPrefix() = runBlocking {
        Sink().use { sink ->
            val data = payload(8 * TEST_PART)
            val replacement = CountDownLatch(1)
            Loopback(data, TEST_PART, sink.checkpoint) { index ->
                when (index) {
                    1 -> {
                        replacement.awaitRequest()
                        Response.RETRY
                    }
                    4 -> {
                        replacement.countDown()
                        Response.PARTIAL
                    }
                    else -> Response.PARTIAL
                }
            }.use { server ->
                val failure = runCatching { sink.receive(server, Strategy.WINDOW, CONNECTIONS) }.exceptionOrNull()
                assertTrue(failure.toString(), failure is DownloadRetryableHttpFailure)
                failure as DownloadRetryableHttpFailure
                assertEquals(503, failure.status)
                assertEquals("17", failure.retryAfter)
            }
            sink.assertPrefix(data, TEST_PART)
            resumeWithProductionWaves(sink, data)
        }
    }

    @Test fun productionParallelStrategiesCommitVerifiedPrefixBeforeReportingRetry() = runBlocking {
        for (strategy in listOf(Strategy.WAVES, Strategy.ADVANCED, Strategy.SMART)) {
            Sink().use { sink ->
                val data = payload(7 * TEST_PART + 13)
                Loopback(data, TEST_PART, sink.checkpoint) { index ->
                    if (index == 1) Response.RETRY else Response.PARTIAL
                }.use { server ->
                    val failure = runCatching { sink.receive(server, strategy, CONNECTIONS) }.exceptionOrNull()
                    assertTrue(failure.toString(), failure is DownloadRetryableHttpFailure)
                    assertEquals("17", (failure as DownloadRetryableHttpFailure).retryAfter)
                }
                sink.assertPrefix(data, TEST_PART)
                resumeWithProductionWaves(sink, data)
            }
        }
    }

    @Test fun cancellingWithAHoleLeavesOnlyTheSyncedPrefix() = runBlocking {
        Sink().use { sink ->
            val data = payload(8 * TEST_PART)
            val slow = CountDownLatch(1)
            val replacement = CountDownLatch(1)
            Loopback(data, TEST_PART, sink.checkpoint) { index ->
                when (index) {
                    1 -> slow.awaitRequest()
                    4 -> replacement.countDown()
                }
                Response.PARTIAL
            }.use { server ->
                val transfer = async { sink.receive(server, Strategy.WINDOW, CONNECTIONS) }
                try {
                    withContext(Dispatchers.IO) { replacement.awaitRequest() }
                } finally {
                    transfer.cancel()
                    slow.countDown()
                    transfer.cancelAndJoin()
                }
                assertTrue(transfer.isCancelled)
            }
            sink.assertPrefix(data, TEST_PART)
            resumeWithProductionWaves(sink, data)
        }
    }

    @Test fun rejectsInvalidResponsesBeforeWritingOrPublishing() = runBlocking {
        for (response in listOf(Response.FULL, Response.WRONG_RANGE, Response.CHANGED_ETAG,
            Response.REDIRECT, Response.TRUNCATED)) {
            for (strategy in Strategy.entries) {
                Sink().use { sink ->
                    Loopback(payload(2 * TEST_PART), TEST_PART, sink.checkpoint) { response }.use { server ->
                        val failure = runCatching { sink.receive(server, strategy, CONNECTIONS) }.exceptionOrNull()
                        assertTrue("$strategy accepted $response: $failure", failure is IOException)
                        sink.assertPrefix(server.data, 0)
                    }
                }
            }
        }
    }

    @Test fun optInProductionWindowWritesOnlyVerifiedContiguousBytes() = runBlocking {
        Sink().use { sink ->
            Loopback(payload(6 * TEST_PART + 17), TEST_PART, sink.checkpoint) { Response.PARTIAL }.use { server ->
                assertTrue(sink.receive(server, Strategy.ADVANCED, CONNECTIONS))
                assertTrue(server.peakRequests.get() <= CONNECTIONS)
                sink.assertComplete(server.data)
            }
        }
    }

    @Test fun adaptiveGeometryCutsRequestsUnderSameHardHostCapWithoutChangingBytes() = runBlocking {
        val mib = 1024 * 1024
        val data = payload(8 * mib)
        for ((enabled, expected) in listOf(false to 16, true to 2)) {
            Sink().use { sink ->
                Loopback(data, 512 * 1024, sink.checkpoint).use { server ->
                    val hardCap = DownloadHostConnections(2)
                    val workers = plannedAdaptiveRangeWorkers(32, hardCap.limit, enabled, 0, true)
                    assertTrue(sink.receiveProductionGeometry(server, workers, hardCap))
                    assertEquals(expected, server.requests.size)
                    assertTrue(server.peakRequests.get() in 1..2)
                    assertTrue(server.peakReservations.get() <= 16L * mib)
                    assertTrue(server.requests.all { it.validator == VALIDATOR })
                    sink.assertComplete(data)
                }
            }
        }
    }

    @Test fun benchmarkLoopback() = runBlocking {
        assumeTrue(System.getenv("REIVEX_HTTP_RANGE_BENCHMARK") == "1")
        val partBytes = 512 * 1024
        val data = payload(32 * partBytes)
        val results = listOf(Strategy.WAVES to 4, Strategy.WINDOW to 4, Strategy.WINDOW to 8)
        val scenarios = linkedMapOf(
            "uniforme" to emptySet(),
            "lentas-no-início" to setOf(0, 8, 16, 24),
            "lentas-no-meio" to setOf(2, 10, 18, 26),
            "lentas-agrupadas" to setOf(0, 5, 10, 15),
        )
        for ((strategy, budget) in results) {
            Sink().use { sink ->
                Loopback(data, partBytes, sink.checkpoint).use { server ->
                    assertTrue(sink.receive(server, strategy, budget))
                    sink.assertComplete(data)
                }
            }
        }
        println("HTTP RANGE BENCHMARK 127.0.0.1, 16 MiB, 512 KiB, 4 conexões, 4 repetições; SHA-256 ${digest(data)}")
        for ((scenario, slow) in scenarios) {
            val timings = results.associateWith { mutableListOf<Long>() }
            repeat(4) { repetition ->
                val rotation = repetition % results.size
                for ((strategy, budget) in results.drop(rotation) + results.take(rotation)) {
                    Sink().use { sink ->
                        Loopback(data, partBytes, sink.checkpoint) { index ->
                            Thread.sleep(if (index in slow) 160 else 15)
                            Response.PARTIAL
                        }.use { server ->
                            val start = System.nanoTime()
                            assertTrue(sink.receive(server, strategy, budget))
                            timings.getValue(strategy to budget).add(System.nanoTime() - start)
                            assertTrue(server.peakRequests.get() <= CONNECTIONS)
                            assertTrue(server.peakReservations.get() <= budget.toLong() * partBytes)
                            assertEquals(32, server.requests.size)
                            sink.assertComplete(data)
                        }
                    }
                }
            }
            for ((plan, samples) in timings) {
                val ordered = samples.sorted()
                val medianMs = (ordered[1] + ordered[2]) / 2_000_000.0
                println("HTTP RANGE BENCHMARK $scenario ${plan.first} ${plan.second / 2} MiB " +
                    "mediana ${"%.1f".format(java.util.Locale.ROOT, medianMs)} ms " +
                    "amostras ${samples.map { it / 1_000_000 }} ms")
            }
        }
    }

    private suspend fun resumeWithProductionWaves(sink: Sink, data: ByteArray) {
        // Model an uncheckpointed tail left by a partial disk write.
        RandomAccessFile(sink.file, "rw").use { it.setLength(TEST_PART * 2L) }
        Loopback(data, TEST_PART, sink.checkpoint).use { server ->
            assertTrue(sink.receive(server, Strategy.WAVES, CONNECTIONS))
            assertEquals(TEST_PART.toLong(), server.requests.minOf { it.offset })
            sink.assertComplete(data)
        }
    }

    private enum class Strategy { WAVES, WINDOW, ADVANCED, SMART }
    internal enum class Response { PARTIAL, FULL, WRONG_RANGE, CHANGED_ETAG, REDIRECT, TRUNCATED, RETRY }

    private class Sink : Closeable {
        val file = File.createTempFile("reivex-range-", ".bin")
        val checkpoint = AtomicLong()
        private val limiter = DownloadGlobalLimiter(::elapsedMillis)

        suspend fun receive(server: Loopback, strategy: Strategy, budgetParts: Int): Boolean =
            RandomAccessFile(file, "rw").use { output ->
                val start = checkpoint.get()
                output.setLength(start)
                output.seek(start)
                var syncedAt = start
                val transfer = DownloadRanges.Transfer(
                    server.url, emptyMap(), start, server.data.size.toLong(), VALIDATOR, limiter, server.url,
                    isDownloading = { true },
                    write = { output.write(it) },
                    sync = {
                        output.fd.sync()
                        syncedAt = output.filePointer
                    },
                    publish = { position, bytes, _ ->
                        assertEquals(syncedAt, position)
                        assertEquals(checkpoint.get() + bytes, position)
                        checkpoint.set(position)
                    },
                )
                val part = server.partBytes.toLong()
                when (strategy) {
                    Strategy.WAVES -> DownloadRanges.receive(transfer, ::elapsedMillis) { position ->
                        val end = minOf(position + part * CONNECTIONS, transfer.total)
                        (position until end step part).map { it until minOf(it + part, end) }
                    }
                    Strategy.ADVANCED -> DownloadRanges.receiveRolling(transfer, ::elapsedMillis, CONNECTIONS) { position ->
                        val end = minOf(position + part * CONNECTIONS, transfer.total)
                        (position until end step part).map { it until minOf(it + part, end) }
                    }
                    Strategy.SMART -> DownloadRanges.receiveSmart(
                        transfer, ::elapsedMillis, CONNECTIONS, part, budgetParts * part,
                    ) { position -> listOf(position until minOf(position + part, transfer.total)) }
                    Strategy.WINDOW -> receiveDownloadRangeWindow(
                        transfer, part, CONNECTIONS, part * budgetParts, ::elapsedMillis,
                    )
                }
            }

        suspend fun receiveProductionGeometry(
            server: Loopback, workers: Int, hardCap: DownloadHostConnections,
        ): Boolean = RandomAccessFile(file, "rw").use { output ->
            output.setLength(0)
            val total = server.data.size.toLong()
            val transfer = DownloadRanges.Transfer(
                server.url, emptyMap(), 0, total, VALIDATOR, limiter, server.url,
                hostConnections = hardCap, isDownloading = { true },
                write = { output.write(it) }, sync = { output.fd.sync() },
                publish = { position, _, _ -> checkpoint.set(position) },
            )
            DownloadRanges.receive(transfer, ::elapsedMillis) { position ->
                downloadSegmentWave(position, total, workers, "4", false)
            }
        }

        fun assertPrefix(data: ByteArray, size: Int) {
            assertEquals(size.toLong(), checkpoint.get())
            assertArrayEquals(data.copyOfRange(0, size), file.readBytes())
        }

        fun assertComplete(data: ByteArray) {
            assertEquals(data.size.toLong(), checkpoint.get())
            assertEquals(digest(data), digest(file.readBytes()))
        }

        override fun close() { file.delete() }
    }

    internal data class Request(val offset: Long, val validator: String?)

    internal class Loopback(
        val data: ByteArray,
        val partBytes: Int,
        private val checkpoint: AtomicLong,
        private val respond: (Int) -> Response = { Response.PARTIAL },
    ) : Closeable {
        private val executor = Executors.newCachedThreadPool()
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/file"
        private val active = AtomicInteger()
        val peakRequests = AtomicInteger()
        val peakReservations = AtomicLong()
        val requests = ConcurrentLinkedQueue<Request>()
        private val acceptor = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    executor.execute { socket.use(::serve) }
                }
            } catch (failure: IOException) {
                if (!server.isClosed) throw failure
            }
        }

        private fun serve(socket: Socket) {
            try {
                socket.soTimeout = 8_000
                socket.tcpNoDelay = true
                val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestPath = input.readLine()?.split(' ')?.getOrNull(1)
                val headers = linkedMapOf<String, String>()
                while (true) {
                    val line = input.readLine()?.takeIf { it.isNotEmpty() } ?: break
                    headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                }
                val output = socket.getOutputStream()
                fun send(status: String, length: Int = 0, vararg responseHeaders: String) {
                    val lines = listOf("HTTP/1.1 $status", "Connection: close", "Content-Length: $length") +
                        responseHeaders
                    output.write(lines.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
                }
                val range = RANGE.matchEntire(headers["range"].orEmpty())
                if (range == null) {
                    send("400 Bad Request")
                    return
                }
                val (first, last) = range.destructured
                val start = first.toInt()
                val end = last.toInt() + 1
                requests.add(Request(start.toLong(), headers["if-range"]))
                peakReservations.accumulateAndGet(end - checkpoint.get(), ::maxOf)
                peakRequests.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                var activeResponse = true
                fun finishRequest() {
                    if (activeResponse) active.decrementAndGet()
                    activeResponse = false
                }
                try {
                    val response = if (requestPath == "/moved") Response.PARTIAL else respond(start / partBytes)
                    when (response) {
                        Response.REDIRECT -> {
                            finishRequest()
                            send("302 Found", 0, "Location: /moved")
                        }
                        Response.RETRY -> {
                            finishRequest()
                            send("503 Service Unavailable", 0, "Retry-After: 17")
                        }
                        Response.FULL -> {
                            finishRequest()
                            send("200 OK")
                        }
                        else -> {
                            val reportedTotal = data.size + if (response == Response.WRONG_RANGE) 1 else 0
                            val etag = if (response == Response.CHANGED_ETAG) "\"changed\"" else VALIDATOR
                            send("206 Partial Content", end - start,
                                "Content-Range: bytes $start-${end - 1}/$reportedTotal", "ETag: $etag")
                            output.write(data, start, end - start - 1)
                            // A replacement can only start after the client has seen the last byte.
                            finishRequest()
                            if (response != Response.TRUNCATED) output.write(data[end - 1].toInt())
                        }
                    }
                } finally {
                    finishRequest()
                }
            } catch (_: IOException) {
                // Rejected or cancelled responses may close the client socket early.
            }
        }

        override fun close() {
            server.close()
            acceptor.join()
            executor.shutdownNow()
        }
    }

    private companion object {
        const val CONNECTIONS = 4
        const val TEST_PART = 32 * 1024
        const val VALIDATOR = "\"fixture\""
        val RANGE = Regex("bytes=(\\d+)-(\\d+)")
        fun elapsedMillis() = System.nanoTime() / 1_000_000L
        fun payload(size: Int) = ByteArray(size).also { java.util.Random(27).nextBytes(it) }
        fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it) }
        fun CountDownLatch.awaitRequest() {
            check(await(8, TimeUnit.SECONDS)) { "Timed out waiting for loopback request" }
        }
    }
}
