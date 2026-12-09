package com.reivex.browser.downloads

import android.app.Application
import android.os.PowerManager
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class DownloadThermalEngineTest {
    @Test fun hotDeviceKeepsDirectHttpQueuedWithoutConnectingThenCoolDeviceRunsIt() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val power = shadowOf(context.getSystemService(PowerManager::class.java))
        val prefs = DownloadAdvancedPreferences(context)
        val store = DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val count = AtomicInteger()
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val endpoint = thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        count.incrementAndGet()
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        // No MediaStore write needed: we're testing admission and a real HTTP attempt.
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            flush()
                        }
                    }
                } catch (failure: Exception) {
                    if (!server.isClosed) throw failure
                }
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            prefs.set(AdvancedDownloadFlag.DEFER_THERMAL, true)
            val item = store.enqueue("http://127.0.0.1:${server.localPort}/file.txt", "file.txt", "", "", "SHA-256",
                emptyMap(), recordQueueActivity = false)
            // Keep this fixture on the app's existing legacy staging path; no
            // emulated MediaStore provider is needed for a transport admission test.
            val partial = store.partial(item.id).apply { writeBytes(byteArrayOf(42)) }
            val messages = mutableListOf<String>()
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
            val engine = DownloadEngine(context, store)
            assertTrue(withTimeout(10_000) { engine.run({ messages.add(it) }) })
            assertTrue(messages.contains("Aguardando o aparelho esfriar para iniciar downloads"))
            assertEquals(0, count.get())
            assertEquals(1L, partial.length())
            assertEquals("QUEUED", store.get(item.id)?.state)
            assertEquals(0, store.get(item.id)?.json?.optInt("attempts"))
            assertEquals(0L, store.get(item.id)?.json?.optLong("nextAttempt"))

            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_MODERATE)
            assertFalse(withTimeout(10_000) { engine.run({}) })
            val finished = requireNotNull(store.get(item.id))
            assertTrue("Expected the real HTTP attempt; state=${finished.state}: ${finished.json.optString("message")}",
                count.get() > 0)
            assertEquals("ERROR", finished.state)
        } finally {
            prefs.set(AdvancedDownloadFlag.DEFER_THERMAL, false)
            power.setCurrentThermalStatus(PowerManager.THERMAL_STATUS_NONE)
            ShadowStatFs.unregisterStats(store.directory)
            server.close()
            endpoint.join(3_000)
        }
    }
}
