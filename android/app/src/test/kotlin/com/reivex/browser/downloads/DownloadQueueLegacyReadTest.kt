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
    @Test fun externalOfferReachesCompletedInTheEngineWithoutWastingItsSingleGet() = runBlocking {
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
}
