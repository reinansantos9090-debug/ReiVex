package com.reivex.browser.downloads

import android.app.Application
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TransferHostPauseStoreTest {
    @Test fun pausesReviewedRowsOnlyAndPreservesCheckpointAcrossStoreReopen() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val codec = object : DownloadSecretCodec {
            private val records = ConcurrentHashMap<String, String>()
            override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
            override fun decrypt(text: String) = checkNotNull(records[text])
        }
        val store = DownloadStore(app, codec)
        val scope = DEFAULT_DOWNLOAD_QUEUE_GROUP_ID
        val other = store.createDownloadQueue("Outra fila")
        suspend fun enqueue(host: String, filename: String) =
            store.enqueue("https://$host/$filename", filename, "", "", "SHA-256", emptyMap())

        val hit = enqueue("example.test", "whole.bin")
        val moved = enqueue("example.test", "move.bin")
        val rebound = enqueue("example.test", "rebound.bin")
        val finalizing = enqueue("example.test", "finalizing.bin")
        val independent = enqueue("sub.example.test", "same.site")
        val inOtherQueue = enqueue("example.test", "other.bin")
        store.assignDownloadQueue(inOtherQueue.id, other.id)
        val partial = store.partial(hit.id)
        partial.writeBytes(byteArrayOf(1, 2, 3))
        val earliest = System.currentTimeMillis() + 60_000
        store.mutate(hit.id) { it.put("state", "WAITING").put("bytes", 3).put("earliestStart", earliest).put("nextAttempt", earliest) }

        val candidate = TransferHostPausePolicy.choices(store.all(), scope, store::secret)
            .first { it.host == "example.test" }
        assertEquals(setOf(hit.id, moved.id, rebound.id, finalizing.id), candidate.targets.map { it.id }.toSet())

        store.assignDownloadQueue(moved.id, other.id)
        store.control(rebound.id, "pause")
        // Renewing the same host with authentication changes the sealed request,
        // even if the new request's host and current queue match the old preview.
        store.updateSource(rebound.id, "https://example.test/rebound.bin", mapOf("Authorization" to "Basic ZGVtbw=="),
            "", "SHA-256", "")
        store.mutate(finalizing.id) { it.put("state", "SAVING") }
        val newRow = enqueue("example.test", "new.bin")

        val result = performTransferHostPause(scope, candidate.targets, store::pauseReviewedHostTransfer)
        assertEquals(TransferHostPauseResult(changed = 1, skipped = 3, failed = 0), result)
        val reopened = DownloadStore(app, codec)
        val paused = checkNotNull(reopened.get(hit.id))
        assertEquals("PAUSED", paused.state)
        assertEquals(3L, paused.bytes)
        assertEquals(earliest, paused.json.optLong("earliestStart"))
        assertEquals(earliest, paused.json.optLong("nextAttempt"))
        assertEquals(listOf<Byte>(1, 2, 3), partial.readBytes().toList())
        assertEquals("SAVING", reopened.get(finalizing.id)?.state)
        for (item in listOf(moved, rebound, independent, inOtherQueue, newRow)) {
            assertEquals("QUEUED", reopened.get(item.id)?.state)
        }
        assertTrue(TransferHostPausePolicy.choices(reopened.all(), scope, reopened::secret)
            .flatMap { it.targets }.none { it.id == rebound.id })
    }
}
