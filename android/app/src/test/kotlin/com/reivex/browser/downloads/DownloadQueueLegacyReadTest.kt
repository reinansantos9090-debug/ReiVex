package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.robolectric.shadows.ShadowStatFs
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadQueueLegacyReadTest {
    @Test fun queueUsesDatabaseIdentityAndPreservesUnreadableRowsWithoutLosingOtherDownloads() {
        val context = RuntimeEnvironment.getApplication()
        val db = ReiVexDownloadsDatabase.shared(context)
        val fixtures = mapOf(
            "37f28ca0-b29c-44bc-b850-79afb9014100" to """{"name":"legacy.mp4","state":"WAITING","bytes":10}""",
            "37f28ca0-b29c-44bc-b850-79afb9014101" to """{"id":"37f28ca0-b29c-44bc-b850-79afb9014100","name":"other.pdf","state":"PAUSED","bytes":18,"virtualUri":"content://wrong.test/37f28ca0-b29c-44bc-b850-79afb9014100/other.pdf"}""",
            "37f28ca0-b29c-44bc-b850-79afb9014102" to "unreadable legacy row",
        )
        db.transaction { sql ->
            for ((id, data) in fixtures) {
                sql.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id)
                    put("data", data)
                })
            }
        }
        val store = DownloadStore(context)
        val snapshot = store.queueRead()
        val ids = fixtures.keys.toList()
        assertEquals(1, snapshot.unreadableRows)
        assertEquals(listOf(ids[1], ids[0]), snapshot.items.map { it.id })
        assertEquals(10L, store.get(ids[0])?.bytes)
        assertEquals(18L, store.get(ids[1])?.bytes)
        assertEquals(listOf(ids[0], "legacy.mp4"), store.get(ids[0])?.virtualUri?.pathSegments)
        assertEquals(listOf(ids[1], "other.pdf"), store.get(ids[1])?.virtualUri?.pathSegments)
        assertEquals("${context.packageName}.downloads", store.get(ids[1])?.virtualUri?.authority)
        assertNull(store.latestCompletedRecordUndo(DEFAULT_BROWSER_PROFILE_ID))
        assertNull(store.get(ids[2]))
        // Listing does not rewrite or delete user data, even when it cannot be decoded.
        db.read { sql ->
            sql.rawQuery("SELECT id,data FROM native_downloads", null).use { rows ->
                val retained = buildMap {
                    while (rows.moveToNext()) put(rows.getString(0), rows.getString(1))
                }
                assertEquals(fixtures, retained)
            }
        }
        val second = store.mutate(ids[1]) { it.put("bytes", 19) }
        assertEquals(ids[1], second.id)
        assertEquals(10L, store.get(ids[0])?.bytes)
        assertEquals(19L, store.get(ids[1])?.bytes)
    }
    @Test fun externalReviewReachesCompletedInTheEngineWithoutWastingItsSingleGet() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(app, codec)
        ReiVexPreferences(app).setPreference("downloads.connections", "4")
        val payload = ByteArray(5 * 1024 * 1024) { (it % 251).toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val requests = ConcurrentLinkedQueue<List<String>>()
        val serverFailure = AtomicReference<Exception?>(null)
        val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val server = thread(isDaemon = true) {
            while (!listener.isClosed) try {
                listener.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val reader = socket.getInputStream().bufferedReader()
                    val request = generateSequence { reader.readLine() }.takeWhile { it.isNotBlank() }.toList()
                    requests.add(request)
                    socket.getOutputStream().apply {
                        if (requests.size == 1 && request.firstOrNull()?.startsWith("GET ") == true &&
                            request.none { it.startsWith("Range:", ignoreCase = true) } &&
                            request.any { it.equals("User-Agent: Sender-Fixture", ignoreCase = true) }) {
                            write(("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n" +
                                "Accept-Ranges: bytes\r\nETag: \"fixture\"\r\nContent-Type: application/octet-stream\r\n" +
                                "Connection: close\r\n\r\n").toByteArray())
                            write(payload)
                        } else write("HTTP/1.1 410 Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            } catch (e: Exception) {
                if (!listener.isClosed) serverFailure.compareAndSet(null, e)
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            val item = store.enqueue(
                "http://127.0.0.1:${listener.localPort}/opaque-document", "fixture.bin", "", digest, "SHA-256",
                mapOf("User-Agent" to "Sender-Fixture"), recordQueueActivity = false, externalInitialGet = true,
            )
            withTimeout(20_000) { DownloadEngine(app, store).run({}) }
            val done = checkNotNull(store.get(item.id))
            assertEquals(done.json.optString("message"), "COMPLETE", done.state)
            assertEquals(1, requests.size)
            assertArrayEquals(payload, File(checkNotNull(Uri.parse(done.output).path)).readBytes())
            assertNull(serverFailure.get())
        } finally {
            listener.close()
            server.join(3_000)
            ShadowStatFs.unregisterStats(store.directory)
        }
    }
    @Test fun protectedMetadataReviewBoundsHeadRetriesAndRespectsServerDelay() = runBlocking {
        suspend fun assertHeadRequests(status: String, expectedSource: String, count: Int = 1, retryAfter: String? = null) {
            java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
                val requests = java.util.concurrent.ConcurrentLinkedQueue<String>()
                val server = kotlin.concurrent.thread(isDaemon = true) {
                    while (!listener.isClosed) {
                        val socket = try { listener.accept() } catch (_: java.net.SocketException) { break }
                        socket.use {
                            it.soTimeout = 3_000
                            val reader = it.getInputStream().bufferedReader()
                            requests.add(checkNotNull(reader.readLine()))
                            while (!reader.readLine().isNullOrBlank()) Unit
                            val retryHeader = retryAfter?.let { seconds -> "Retry-After: $seconds\r\n" }.orEmpty()
                            it.getOutputStream().write(("HTTP/1.1 $status\r\n" +
                                "Connection: close\r\n$retryHeader\r\n").toByteArray())
                        }
                    }
                }
                try {
                    val result = withTimeout(7_000) {
                        DownloadSizeProbe.inspectExternalReviewHeaders("http://127.0.0.1:${listener.localPort}/opaque",
                            emptyMap())
                    }
                    assertEquals(expectedSource, result.source)
                    assertNull(result.bytes)
                    assertEquals(List(count) { "HEAD /opaque HTTP/1.1" }, requests.toList())
                } finally {
                    listener.close()
                    server.join(3_000)
                }
            }
        }
        assertHeadRequests("405 Method Not Allowed", "head-not-supported")
        assertHeadRequests("410 Gone", "head-review-gone")
        assertHeadRequests("429 Too Many Requests", "head-review-delayed", retryAfter = "120")
        assertHeadRequests("200 OK", "head-metadata-missing", count = 4)
    }

    @Test fun externalOpaqueReviewAndTransferKeepFirstGetAndDoNotForwardCredentials() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(app, codec)
        ReiVexPreferences(app).setPreference("downloads.connections", "8")
        val payload = ByteArray(5 * 1024 * 1024) { (it % 251).toByte() }
        byteArrayOf(0, 0, 0, 24, 102, 116, 121, 112, 105, 115, 111, 109).copyInto(payload)
        val originRequests = ConcurrentLinkedQueue<List<String>>()
        val deliveryRequests = ConcurrentLinkedQueue<List<String>>()
        val failures = ConcurrentLinkedQueue<Exception>()
        val local = InetAddress.getByName("127.0.0.1")
        val gateway = ServerSocket(0, 8, local)
        val delivery = ServerSocket(0, 8, local)
        fun runServer(
            listener: ServerSocket,
            requests: ConcurrentLinkedQueue<List<String>>,
            writeResponse: (String, String, java.io.OutputStream) -> Unit,
        ) = thread(isDaemon = true) {
            while (!listener.isClosed) try {
                listener.accept().use { socket ->
                    socket.soTimeout = 3_000
                    val reader = socket.getInputStream().bufferedReader()
                    val request = generateSequence { reader.readLine() }.takeWhile { it.isNotBlank() }.toList()
                    requests.add(request)
                    val (method, path) = request.first().split(' ')
                    socket.getOutputStream().apply {
                        writeResponse(method, path, this)
                        flush()
                    }
                }
            } catch (error: Exception) {
                if (!listener.isClosed) failures.add(error)
            }
        }
        val expired = "HTTP/1.1 410 Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        val deliveryPath = "/delivery/opaque?ticket=not%2Fa%2Freal%2Btoken&order=2&order=1"
        val inboundPath = "/handoff/opaque?ticket=one%2Btwo%2Fthree"
        val firstServer = runServer(gateway, originRequests) { _, path, output ->
            val location = when (path) {
                inboundPath -> "/handoff/continue?step=1%2B2"
                "/handoff/continue?step=1%2B2" -> "http://127.0.0.1:${delivery.localPort}$deliveryPath"
                else -> null
            }
            val response = if (location == null) expired else
                "HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            output.write(response.toByteArray())
        }
        var getCount = 0 // Accessed only by the single delivery fixture thread.
        var headCount = 0
        val secondServer = runServer(delivery, deliveryRequests) { method, path, output ->
            if (path != deliveryPath || (method == "GET" && ++getCount != 1)) output.write(expired.toByteArray())
            else if (method == "HEAD" && ++headCount == 1) {
                output.write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            } else {
                val length = if (method == "HEAD" && headCount == 2) "" else "Content-Length: ${payload.size}\r\n"
                output.write(("HTTP/1.1 200 OK\r\n${length}Accept-Ranges: bytes\r\n" +
                    "ETag: \"opaque-fixture\"\r\nContent-Type: video/mp4\r\n" +
                    "Content-Disposition: attachment; filename*=UTF-8''Aula%20de%20teste.mp4\r\n" +
                    "Connection: close\r\n\r\n").toByteArray())
                if (method == "GET") output.write(payload)
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 180_000)
            val url = "http://127.0.0.1:${gateway.localPort}$inboundPath"
            val headers = mapOf("Authorization" to "Bearer synthetic", "Cookie" to "session=synthetic",
                "X-Origin-Only" to "synthetic", "User-Agent" to "Sender-Fixture",
                "Referer" to "http://127.0.0.1:${gateway.localPort}/private/path?q=synthetic")
            val plan = checkNotNull(planDownloadReviewMetadata(url, fromBrowser = false,
                hlsHint = false, externalReview = true))
            assertTrue(plan.headersOnly)
            val metadata = DownloadSizeProbe.inspectExternalReviewHeaders(plan.url, headers)
            assertEquals(List(3) { "HEAD $deliveryPath HTTP/1.1" }, deliveryRequests.map { it.first() })
            assertEquals(payload.size.toLong(), metadata.bytes)
            assertEquals("video/mp4", metadata.mime)
            assertEquals("Aula de teste.mp4", metadata.directDispositionName)
            val name = suggestedDownloadReviewName("download", metadata.name,
                metadata.directDispositionName, canSuggestName = true)
            val item = store.enqueue(url, name, "", "", "SHA-256", headers,
                automaticName = true, recordQueueActivity = false, externalInitialGet = true,
                detectedSize = metadata.bytes, detectedExact = metadata.exact)
            withTimeout(20_000) { DownloadEngine(app, store).run({}) }
            val done = checkNotNull(store.get(item.id))
            assertEquals(done.json.optString("message"), "COMPLETE", done.state)
            assertEquals(payload.size.toLong(), done.total)
            assertEquals(payload.size.toLong(), done.bytes)
            assertEquals("Aula de teste.mp4", done.name)
            assertEquals("video/mp4", done.json.optString("mime"))
            assertArrayEquals(payload, File(checkNotNull(Uri.parse(done.output).path)).readBytes())
            assertEquals(List(3) { listOf("HEAD $inboundPath HTTP/1.1", "HEAD /handoff/continue?step=1%2B2 HTTP/1.1") }.flatten() +
                listOf("GET $inboundPath HTTP/1.1", "GET /handoff/continue?step=1%2B2 HTTP/1.1"),
                originRequests.map { it.first() })
            assertEquals(List(3) { "HEAD $deliveryPath HTTP/1.1" } + "GET $deliveryPath HTTP/1.1",
                deliveryRequests.map { it.first() })
            for (request in originRequests) {
                assertTrue(request.any { it.equals("Authorization: Bearer synthetic", true) })
                assertTrue(request.any { it.equals("Cookie: session=synthetic", true) })
                assertTrue(request.any { it.equals("X-Origin-Only: synthetic", true) })
                assertTrue(request.any { it.contains("/private/path?q=synthetic") })
            }
            for (delivered in deliveryRequests) {
                assertTrue(delivered.any { it.equals("User-Agent: Sender-Fixture", true) })
                assertTrue(delivered.any { it.equals("Referer: http://127.0.0.1:${gateway.localPort}/", true) })
                assertFalse(delivered.any { it.substringBefore(':').lowercase() in
                    setOf("authorization", "cookie", "x-origin-only") })
            }
            assertFalse((originRequests.flatten() + deliveryRequests.flatten()).any { it.startsWith("Range:", true) })
            assertTrue(failures.toString(), failures.isEmpty())
        } finally {
            gateway.close()
            delivery.close()
            firstServer.join(3_000)
            secondServer.join(3_000)
            ShadowStatFs.unregisterStats(store.directory)
        }
    }

}
