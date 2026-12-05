package com.reivex.browser.downloads

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DownloadHttpTimeoutTransportTest {
    @Test fun directTransferHonorsAssignedTimeoutInBothTransports() = runBlocking {
        for (okHttp in listOf(false, true)) {
            StallingResponse(partialRange = false).use { server ->
                val options = DownloadHttpTimeoutOverrides(connectSeconds = 3, readSeconds = 1)
                val active = DownloadHttp.connectTransfer(
                    server.url, emptyMap(), 0L, null,
                    timeouts = options, useOkHttp = okHttp, stillActive = { true },
                )
                active.use {
                    assertEquals(3_000, it.connection.connectTimeout)
                    assertEquals(1_000, it.connection.readTimeout)
                    assertEquals(65, it.connection.inputStream.read())
                    try {
                        it.connection.inputStream.read()
                        fail("The response stalled before its second byte.")
                    } catch (_: SocketTimeoutException) {
                        assertTrue(server.bodyHeld())
                    }
                }
                server.assertRequestsContain("GET /sample.bin HTTP/1.1")
            }
        }
    }

    @Test fun stalledConfirmedRangeHonorsOverrideAndAnotherTransferKeepsItsDefaults() = runBlocking {
        StallingResponse(partialRange = true).use { server ->
            val transfer = DownloadRanges.Transfer(
                url = server.url, headers = emptyMap(), start = 1L, total = 3L,
                validator = "\"entity\"", limiter = DownloadGlobalLimiter { System.nanoTime() / 1_000_000L },
                expectedResource = server.url, isDownloading = { true },
                write = {}, sync = {}, publish = { _, _, _ -> },
                timeouts = DownloadHttpTimeoutOverrides(readSeconds = 1),
            )
            try {
                transfer.read(1L..2L)
                fail("The verified range response stalled before its second byte.")
            } catch (_: SocketTimeoutException) {
                assertTrue(server.bodyHeld())
            }
            server.assertRequestsContain("Range: bytes=1-2")
            server.assertRequestsContain("If-Range: \"entity\"")
        }
        StallingResponse(partialRange = false, finishAfterMillis = 1_350).use { server ->
            DownloadHttp.connectTransfer(server.url, emptyMap(), 0L, null, stillActive = { true }).use {
                assertEquals(20_000, it.connection.connectTimeout)
                assertEquals(25_000, it.connection.readTimeout)
                assertArrayEquals(byteArrayOf(65, 66), it.connection.inputStream.use { input -> input.readBytes() })
            }
        }
    }

    private class StallingResponse(partialRange: Boolean, finishAfterMillis: Long? = null) : Closeable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
        private val release = CountDownLatch(1)
        private val gaveUp = CountDownLatch(1)
        private val request = AtomicReference<List<String>>(emptyList())
        private val failure = AtomicReference<Throwable?>()
        val url = "http://127.0.0.1:${server.localPort}/sample.bin"
        private val fixture = thread(isDaemon = true, name = "timeout-test-loopback") {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    request.set(generateSequence(input::readLine).takeWhile { it.isNotEmpty() }.toList())
                    val output = socket.getOutputStream()
                    val status = if (partialRange) "206 Partial Content\r\nContent-Range: bytes 1-2/3\r\n"
                        else "200 OK\r\n"
                    output.write(("HTTP/1.1 " + status + "Content-Length: 2\r\n" +
                        "Content-Type: application/octet-stream\r\nETag: \"entity\"\r\nConnection: close\r\n\r\nA")
                        .toByteArray(Charsets.ISO_8859_1))
                    output.flush()
                    if (!release.await(finishAfterMillis ?: 4_000L, TimeUnit.MILLISECONDS)) {
                        gaveUp.countDown()
                        if (finishAfterMillis != null) {
                            output.write(66)
                            output.flush()
                        }
                    }
                }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }

        fun bodyHeld() = gaveUp.count != 0L

        fun assertRequestsContain(value: String) {
            assertTrue(request.get().any { it.equals(value, ignoreCase = true) })
        }

        override fun close() {
            release.countDown()
            fixture.join(6_000)
            server.close()
            assertFalse(fixture.isAlive)
            failure.get()?.let { throw AssertionError("Loopback fixture failed", it) }
        }
    }
}
