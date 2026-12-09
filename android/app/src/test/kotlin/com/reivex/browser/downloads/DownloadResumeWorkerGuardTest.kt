package com.reivex.browser.downloads

import android.app.Application
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadResumeWorkerGuardTest {
    @Test fun pausedWorkerMustDrainBeforeSameTaskCanResume() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val codec = object : DownloadSecretCodec {
            private val records = ConcurrentHashMap<String, String>()
            override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
            override fun decrypt(text: String) = checkNotNull(records[text])
        }
        val store = DownloadStore(app, codec)
        val item = store.enqueue("https://example.test/part.bin", "part.bin", "", "", "SHA-256", emptyMap())
        val other = store.enqueue("https://example.test/other.bin", "other.bin", "", "", "SHA-256", emptyMap())
        store.control(other.id, "pause")
        val partial = store.partial(item.id)
        val received = byteArrayOf(11, 22, 33)

        // Exercise the real registry and claim with no network or live workers. The registry
        // remains populated across PAUSED, just as after pause while the worker drains.
        val running = DownloadEngine::class.java.getDeclaredField("activeTransfers").run {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(null) as MutableSet<String>)
        }
        assertTrue(running.add(item.id))
        try {
            assertEquals("DOWNLOADING", store.claimPending(item.id, System.currentTimeMillis())?.state)
            partial.writeBytes(received)
            store.mutate(item.id) { it.put("bytes", 3L).put("attempts", 2).put("nextAttempt", 123L) }
            store.control(item.id, "pause")
            val paused = checkNotNull(store.get(item.id))
            assertEquals("PAUSED", paused.state)

            val reopened = DownloadStore(app, codec)
            val failure = assertThrows(IllegalStateException::class.java) {
                reopened.control(item.id, "resume")
            }
            assertEquals("Aguarde a transferência anterior encerrar antes de retomar.", failure.message)
            assertEquals(paused.json.toString(), reopened.get(item.id)?.json?.toString())
            assertArrayEquals(received, partial.readBytes())
            reopened.control(other.id, "resume")
            assertEquals("QUEUED", reopened.get(other.id)?.state)
        } finally {
            running.remove(item.id)
        }

        store.control(item.id, "resume")
        val resumed = checkNotNull(store.get(item.id))
        assertEquals("QUEUED", resumed.state)
        assertEquals(3L, resumed.bytes)
        assertEquals(0, resumed.json.optInt("attempts"))
        assertEquals(0L, resumed.json.optLong("nextAttempt"))
        assertArrayEquals(received, partial.readBytes())
        assertNotNull(store.claimPending(item.id, System.currentTimeMillis()))
    }
    @Test fun duplicateShareCannotRefreshWhilePreviousWorkerDrains() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val codec = object : DownloadSecretCodec {
            private val records = ConcurrentHashMap<String, String>()
            override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
            override fun decrypt(text: String) = checkNotNull(records[text])
        }
        val store = DownloadStore(app, codec)
        val url = "https://example.test/duplicate.bin"
        val task = store.enqueue(url, "duplicate.bin", "", "", "SHA-256", mapOf("User-Agent" to "fixture-original"))
        val partial = store.partial(task.id)
        val received = byteArrayOf(12, 34, 56)
        val deadline = System.currentTimeMillis() + 30 * 60 * 1000
        val running = DownloadEngine::class.java.getDeclaredField("activeTransfers").run {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(null) as MutableSet<String>)
        }
        assertTrue(running.add(task.id))
        try {
            assertEquals("DOWNLOADING", store.claimPending(task.id, System.currentTimeMillis())?.state)
            partial.writeBytes(received)
            store.mutate(task.id) { it.put("bytes", 3L).put(DOWNLOAD_SERVER_RETRY_UNTIL, deadline) }
            store.control(task.id, "pause")
            val paused = checkNotNull(store.get(task.id))
            val duplicate = store.enqueue(url, "duplicate.bin", "", "", "SHA-256", mapOf("User-Agent" to "fixture-new"),
                detectedSize = 100L, detectedExact = true)
            assertEquals(task.id, duplicate.id)
            assertEquals(paused.json.toString(), duplicate.json.toString())
            assertArrayEquals(received, partial.readBytes())
        } finally {
            running.remove(task.id)
        }
        val refreshed = store.enqueue(url, "duplicate.bin", "", "", "SHA-256", mapOf("User-Agent" to "fixture-new"),
            detectedSize = 100L, detectedExact = true)
        assertEquals(task.id, refreshed.id)
        assertEquals("PAUSED", refreshed.state)
        assertEquals(deadline, refreshed.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL))
        assertEquals("fixture-new", store.secret(refreshed).getJSONObject("headers").getString("User-Agent"))
        assertEquals(100L, refreshed.json.optLong("detectedSize"))
        assertEquals(3L, refreshed.bytes)
        assertArrayEquals(received, partial.readBytes())
    }

}
