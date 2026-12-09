package com.reivex.browser.downloads

import android.content.Intent
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ExternalDownloadPreviewTest {
    @Test fun exactExternalUrlKeepsItsQueryAndStartsHeadReviewAutomatically() {
        val target = "https://handoff.example/opaque?ticket=a%2Bb!"
        val exact = externalReviewUrl(Intent.ACTION_SEND, null, target)
        assertEquals(target, exact)
        assertEquals(listOf(target), DownloadSourceSelection.incoming(listOf(target), emptyList(), exact).map { it.url })
        assertTrue(requiresExternalHeaderReview(false, target))
        assertEquals(true, planDownloadReviewMetadata(target, false, false, externalReview = true)?.headersOnly)
        assertFalse(reviewShouldShowPageWarning(target, true, null))
        assertTrue(reviewShouldShowPageWarning(target, true,
            DownloadSizeProbe.Result(null, false, "head-metadata-missing", responsePage = true)))
        assertTrue(DownloadSourceSelection.scopedExternalHeaders(mapOf("Cookie" to "fixture=1"), target,
            "https://another.example/file").isEmpty())
    }

    @Test fun incompleteHeadResponsesAreRetriedWithoutFetchingTheBody() = runBlocking {
        val requests = ConcurrentLinkedQueue<String>()
        val responses = listOf(
            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\n",
            "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\n",
            "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: 8192\r\nContent-Disposition: attachment; filename=v.mp4\r\n",
        )
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                for (response in responses) {
                    try {
                        server.accept().use { socket ->
                            socket.soTimeout = 3000
                            val reader = socket.getInputStream().bufferedReader()
                            requests.add(checkNotNull(reader.readLine()))
                            while (!reader.readLine().isNullOrBlank()) Unit
                            socket.getOutputStream().apply {
                                write((response + "Connection: close\r\n\r\n").toByteArray())
                                flush()
                            }
                        }
                    } catch (_: java.net.SocketException) { break }
                }
            }
            try {
                val result = withTimeout(10_000) {
                    DownloadSizeProbe.inspectExternalReviewHeaders(
                        "http://127.0.0.1:${server.localPort}/opaque", emptyMap())
                }
                assertEquals(List(3) { "HEAD /opaque HTTP/1.1" }, requests.toList())
                assertEquals(8192L, result.bytes)
                assertEquals("v.mp4", result.directDispositionName)
                assertEquals("video/mp4", result.mime)
                assertFalse(result.responsePage)
            } finally {
                server.close()
                worker.join(3000)
            }
        }
    }
}
