package com.reivex.browser.downloads

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadMobileFileLimitEngineTest {
    @Test fun explicitRestartDownloadsSmallFileOverCellularAfterSizeIsConfirmed() = runBlocking {
        negotiate(oversize = false, explicit = true)
    }
    @Test fun oversizeRestartDoesNotTruncateOrProbeAgainOverCellular() = runBlocking {
        negotiate(oversize = true, explicit = true)
    }
    @Test fun smallFileCompletesAfterRejectedRangeAndOneFreshGet() = runBlocking {
        negotiate(oversize = false, explicit = false)
    }
    @Test fun largeFileAfterRejectedRangeKeepsItsPartialAndWaits() = runBlocking {
        negotiate(oversize = true, explicit = false)
    }

    private suspend fun negotiate(oversize: Boolean, explicit: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val network = checkNotNull(manager.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        assertTrue(mobileFileSizeRestricted(app))
        ReiVexPreferences(app).setPreference(DOWNLOAD_MOBILE_FILE_LIMIT, "10")
        val store = DownloadStore(app, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val oldBytes = ByteArray(1024) { 0x66 }
        val replacement = ByteArray(4096) { (it % 251).toByte() }
        val requests = mutableListOf<List<String>>()
        val error = AtomicReference<Exception?>()

        ServerSocket(0, 2, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { listener ->
            listener.soTimeout = 10_000
            val item = store.enqueue("http://127.0.0.1:${listener.localPort}/file.bin", "test.bin", "", "", "SHA-256",
                emptyMap(), recordQueueActivity = false)
            val partial = store.partial(item.id).apply { writeBytes(oldBytes) }
            store.mutate(item.id) {
                it.put("bytes", if (explicit) 0 else oldBytes.size).put("generation", 3)
                    .put("total", if (explicit) -1 else 32768).put("validator", "\"old\"").put("restart", explicit)
            }
            val server = thread(isDaemon = true) {
                try {
                    repeat(if (explicit) 1 else 2) { index ->
                        listener.accept().use { socket ->
                            socket.soTimeout = 5_000
                            val reader = socket.getInputStream().bufferedReader()
                            requests += generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).toList()
                            // The path has already reached the server, but no accepted headers
                            // yet authorize replacing the bytes, even after receiving a 416.
                            check(partial.readBytes().contentEquals(oldBytes))
                            val out = socket.getOutputStream()
                            if (!explicit && index == 0) {
                                out.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray())
                            } else {
                                val length = if (oversize) 11 * 1024 * 1024 else replacement.size
                                out.write(("HTTP/1.1 200 OK\r\nContent-Length: $length\r\n" +
                                    "Content-Type: application/octet-stream\r\nConnection: close\r\n\r\n").toByteArray())
                                if (!oversize) out.write(replacement)
                            }
                            out.flush()
                        }
                    }
                } catch (failure: Exception) { error.set(failure) }
            }
            try {
                ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
                val engine = DownloadEngine(app, store)
                assertEquals(oversize, withTimeout(20_000) { engine.run({}) })
                server.join(2_000)
                assertNull(error.get())
                assertEquals(if (explicit) 1 else 2, requests.size)
                if (!explicit) assertTrue(requests.first().any { it.equals("Range: bytes=1024-", true) })
                assertTrue(requests.last().none { it.startsWith("Range:", true) || it.startsWith("If-Range:", true) })
                val result = checkNotNull(store.get(item.id))
                assertEquals(result.json.optString("message"), if (oversize) "WAITING" else "COMPLETE", result.state)
                if (oversize) {
                    assertEquals(3L, result.generation)
                    assertEquals(if (explicit) 0L else oldBytes.size.toLong(), result.bytes)
                    assertEquals(0, result.json.optInt("attempts"))
                    assertArrayEquals(oldBytes, partial.readBytes())
                    // Close the fixture: a second attempt cannot acquire headers, and
                    // must leave the hold and retry accounting unchanged.
                    listener.close()
                    assertTrue(withTimeout(5_000) { engine.run({}) })
                    assertEquals(0, store.get(item.id)?.json?.optInt("attempts"))
                } else {
                    assertEquals(4L, result.generation)
                    assertFalse(result.json.optBoolean("restart"))
                    assertArrayEquals(replacement, File(checkNotNull(Uri.parse(result.output).path)).readBytes())
                }
            } finally {
                listener.close()
                server.join(2_000)
                ShadowStatFs.unregisterStats(store.directory)
            }
        }
    }
}
