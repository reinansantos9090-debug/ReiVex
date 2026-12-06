package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DownloadHttpRequestGaugeTest {
    @Test fun countsOverlappingRequestsAndClosesEachLeaseExactlyOnce() {
        val gauge = DownloadHttpRequestGauge()
        val acquired = CountDownLatch(4)
        val release = CountDownLatch(1)
        val workers = List(4) {
            thread(isDaemon = true) {
                gauge.begin().use { lease ->
                    acquired.countDown()
                    if (release.await(5, TimeUnit.SECONDS)) lease.close()
                }
            }
        }
        try {
            check(acquired.await(5, TimeUnit.SECONDS))
            assertEquals(4, gauge.activeRequests)
        } finally {
            release.countDown()
            workers.forEach { it.join(5_000) }
        }
        assertEquals(0, gauge.activeRequests)
    }

    @Test fun subscribersObserveAnActiveHandleAndItsTerminalZero() = runBlocking {
        val gauge = DownloadHttpRequestGauge()
        val values = Channel<Int>(Channel.UNLIMITED)
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            gauge.activeRequestCount.take(3).collect { values.send(it) }
        }
        withTimeout(2_000) {
            assertEquals(0, values.receive())
            gauge.begin().use { assertEquals(1, values.receive()) }
            assertEquals(0, values.receive())
            observer.join()
        }
    }

    @Test fun bodyMeasurementCanEndBeforeLocalFinalizationWithoutReleasingPermit() {
        val gauge = DownloadHttpRequestGauge()
        val connection = object : HttpURLConnection(URL("http://localhost")) {
            override fun disconnect() = Unit
            override fun usingProxy(): Boolean = false
            override fun connect() = Unit
        }
        var permits = 1
        DownloadHttpResponse(connection, AutoCloseable { permits-- }, gauge.begin()).use {
            it.endBodyMeasurement()
            assertEquals(0, gauge.activeRequests)
            assertEquals(1, permits)
        }
        assertEquals(0, gauge.activeRequests)
        assertEquals(0, permits)
    }

    @Test fun disconnectFailureStillClosesRequestAndHostPermit() {
        val gauge = DownloadHttpRequestGauge()
        val connection = object : HttpURLConnection(URL("http://localhost")) {
            override fun disconnect() { throw IllegalStateException("Disconnect failed") }
            override fun usingProxy(): Boolean = false
            override fun connect() = Unit
        }
        var permits = 1
        val response = DownloadHttpResponse(connection, AutoCloseable { permits-- }, gauge.begin())
        assertEquals("Disconnect failed", runCatching { response.close() }.exceptionOrNull()?.message)
        assertEquals(0, gauge.activeRequests)
        assertEquals(0, permits)
    }
}
