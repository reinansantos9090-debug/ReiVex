package com.reivex.browser.downloads

import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Application
import android.app.NotificationManager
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
import org.robolectric.Shadows.shadowOf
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
            assertNull(finished.currentFailureNotice())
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

    @Test fun partialResponsePersistsOnlyReceivedBodyBytes() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(context, codec)
        val request = AtomicReference<String>()
        val serverError = AtomicReference<Throwable>()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val endpoint = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 2_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    request.set(reader.readLine())
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                            "Content-Length: 32\r\nConnection: close\r\n\r\n").toByteArray())
                        write("abcdefgh".toByteArray())
                        flush()
                    }
                }
            }.onFailure(serverError::set)
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            val item = store.enqueue(
                "http://127.0.0.1:${server.localPort}/short.bin",
                "short.bin", "", "", "SHA-256", emptyMap(), recordQueueActivity = false,
            )
            store.partial(item.id).writeBytes(byteArrayOf(42))
            withTimeout(10_000) { DownloadEngine(context, store).run({}) }
            assertTrue(requireNotNull(request.get()).startsWith("GET "))
            val persisted = requireNotNull(DownloadStore(context, codec).get(item.id))
            assertEquals("WAITING", persisted.state)
            val history = DownloadRetryHistoryPolicy.read(
                persisted.json.optString(DOWNLOAD_RETRY_HISTORY), persisted.generation,
            )
            assertEquals(8L as Long?, history.single().event.measuredBodyBytes)
        } finally {
            ShadowStatFs.unregisterStats(store.directory)
            server.close()
            endpoint.join(3_000)
        }
        assertNull(serverError.get())
    }

    @Test fun immediate404NotifiesOnceWithoutObservingAnActiveSnapshot() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(NotificationManager::class.java)
        shadowOf(context).grantPermissions(POST_NOTIFICATIONS)
        DownloadOutcomeChannels.ensureOriginal(context)
        DownloadOutcomeChannels.setOptIn(context, true)
        val store = DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val endpointFailure = AtomicReference<Throwable>()
        val request = AtomicReference<String>()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val endpoint = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    socket.soTimeout = 2_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    request.set(requireNotNull(reader.readLine()))
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            }.onFailure(endpointFailure::set)
        }
        fun issueNotice() = manager.activeNotifications.singleOrNull { it.tag == DownloadOutcomeChannels.FAILURE_TAG }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            val item = store.enqueue("http://127.0.0.1:${server.localPort}/missing.bin",
                "missing.bin", "", "", "SHA-256", emptyMap(), recordQueueActivity = false)
            // This fixture targets HTTP failure and Android notification delivery, not a fresh
            // MediaStore destination. Resume a private partial as the companion 503 fixture does.
            store.partial(item.id).writeBytes(byteArrayOf(42))
            DownloadSnapshots.refresh(context)
            DownloadScheduling.publish(context)
            assertNull(issueNotice())
            // No UI/Worker progress callback publishes DOWNLOADING before Engine's final refresh.
            withTimeout(10_000) { DownloadEngine(context, store).run({}) }
            val failed = requireNotNull(store.get(item.id))
            val failureContext = "state=${failed.state}; phase=${failed.json.optString("lastFailurePhase")}; " +
                "kind=${failed.json.optString("lastFailureKind")}; HTTP=${failed.json.optInt("lastHttpStatus")}"
            assertTrue("404 endpoint was not reached ($failureContext)", request.get()?.startsWith("GET /missing.bin HTTP/") == true)
            assertEquals(failureContext, "ERROR", failed.state)
            assertEquals(404, failed.json.optInt("lastHttpStatus"))
            val stamped = requireNotNull(failed.currentFailureNotice())
            assertTrue(stamped.handled)
            val posted = requireNotNull(issueNotice())
            assertEquals(DownloadOutcomeNotificationPolicy.FAILURE_CHANNEL_ID, posted.notification.channelId)
            manager.cancel(posted.tag, posted.id)
            DownloadSnapshots.refresh(context)
            DownloadScheduling.publish(context)
            assertNull(issueNotice())

            // Resume invalidates a prior claim even though the existing task generation is retained.
            store.control(item.id, "resume")
            assertEquals(failed.generation, store.get(item.id)?.generation)
            assertNotNull(store.claimPending(item.id, System.currentTimeMillis()))
            val failedAgain = store.mutate(item.id) { it.put("state", "ERROR") }
            val newKey = requireNotNull(failedAgain.currentFailureNotice()).key
            assertFalse(newKey == stamped.key)
            store.handleFailureNotice(stamped.key) { error("Stale failure was delivered") }

            // A live suppressed event may not replay when the user enables notifications again.
            SmartDownloadClipboard(context).setQuietStatus(true)
            DownloadSnapshots.refresh(context)
            DownloadScheduling.publish(context)
            assertTrue(requireNotNull(store.get(item.id)?.currentFailureNotice()).handled)
            SmartDownloadClipboard(context).setQuietStatus(false)
            DownloadSnapshots.refresh(context)
            DownloadScheduling.publish(context)
            assertNull(issueNotice())
        } finally {
            ShadowStatFs.unregisterStats(store.directory)
            DownloadSnapshots.items.value = emptyList()
            server.close()
            endpoint.join(3_000)
        }
        assertNull(endpointFailure.get())
    }

}
