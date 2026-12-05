package com.reivex.browser.downloads

import android.app.Application
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadRetryHistoryEngineTest {
    @Test fun confirmedServerFailureRecordsOnlyTypedRetryMetadata() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val request = AtomicReference<String>()
        val serverError = AtomicReference<Exception>()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val endpoint = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 2_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    request.set(reader.readLine())
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            } catch (failure: Exception) {
                serverError.set(failure)
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            val item = store.enqueue(
                "http://127.0.0.1:${server.localPort}/not-for-history.txt?token=no-local-history",
                "not-for-history.txt", "", "", "SHA-256", emptyMap(), recordQueueActivity = false,
            )
            store.partial(item.id).writeBytes(byteArrayOf(42))
            withTimeout(10_000) { DownloadEngine(context, store).run({}) }
            val finished = requireNotNull(store.get(item.id))
            assertNotNull(request.get())
            assertEquals("WAITING", finished.state)
            assertEquals(1, finished.json.optInt("attempts"))
            val raw = finished.json.optString(DOWNLOAD_RETRY_HISTORY)
            val event = DownloadRetryHistoryPolicy.read(raw, finished.generation).single().event
            assertEquals(DownloadFailureMessage.Phase.CONNECTION, event.phase)
            assertEquals(DownloadRetryHistoryPolicy.Failure.HTTP_STATUS, event.failure)
            assertEquals(503, event.httpStatus)
            assertEquals(finished.json.optLong("nextAttempt"), event.retryAtMs)
            assertTrue(requireNotNull(event.retryAtMs) >= event.occurredAtMs + 30_000L)
            assertNull(event.measuredBodyBytes)
            listOf("127.0.0.1", "token", "not-for-history", "http:", "Service Unavailable").forEach {
                assertFalse(raw.contains(it))
            }
        } finally {
            ShadowStatFs.unregisterStats(store.directory)
            server.close()
            endpoint.join(3_000)
        }
        assertNull(serverError.get())
    }
}
