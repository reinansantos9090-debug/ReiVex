package com.reivex.browser.downloads

import android.app.Application
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReviewedTransferRetryStoreTest {
    @Test fun requeuesOnlyTheReviewedTerminalFailureAndWakesOnce() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            private val records = ConcurrentHashMap<String, String>()
            override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
            override fun decrypt(text: String) = checkNotNull(records[text])
        }
        val store = DownloadStore(app, codec)
        val anotherQueue = store.createDownloadQueue("Outra fila")
        suspend fun failed(name: String): DownloadItem {
            val item = store.enqueue(
                "https://example.test/$name.bin", "$name.bin", "", "", "SHA-256", emptyMap(),
                recordQueueActivity = false,
            )
            store.mutate(item.id) { it.put("state", "DOWNLOADING") }
            return store.mutate(item.id) { it.put("state", "ERROR").put("lastHttpStatus", 500) }
        }

        val untouched = failed("untouched")
        val moved = failed("moved")
        val newer = failed("newer")
        val cancelled = failed("cancelled")
        val renewed = failed("renewed")
        val needsLink = failed("needs-link")
        val throttled = failed("throttled")
        val replayed = failed("replayed")
        val earliest = System.currentTimeMillis() + 60_000
        store.partial(untouched.id).writeBytes(byteArrayOf(1, 2, 3))
        store.mutate(untouched.id) { it.put("bytes", 3L).put("earliestStart", earliest) }
        val targets = listOf(untouched, moved, newer, cancelled, renewed, needsLink, throttled, replayed)
            .map { checkNotNull(ReviewedTransferRetry.from(checkNotNull(store.get(it.id)).json, System.currentTimeMillis())) }

        val occurrence = checkNotNull(store.get(untouched.id)?.currentFailureNotice()).key
        store.handleFailureNotice(occurrence) { /* Notification acknowledgement is not a new failure. */ }
        store.assignDownloadQueue(moved.id, anotherQueue.id)
        store.mutate(newer.id) { it.put("generation", newer.generation + 1) }
        store.mutate(cancelled.id) { it.put("state", "PAUSED") }
        store.updateSource(renewed.id, "https://example.test/renewed.bin",
            mapOf("Authorization" to "Basic ZGVtbw=="), "", "SHA-256", "")
        store.mutate(renewed.id) { it.put("state", "ERROR") }
        store.mutate(needsLink.id) { it.put("lastHttpStatus", 410) }
        store.mutate(throttled.id) { it.put(DOWNLOAD_SERVER_RETRY_UNTIL, earliest).put("lastHttpStatus", 503) }
        store.control(replayed.id, "resume")
        store.mutate(replayed.id) { it.put("state", "DOWNLOADING") }
        store.mutate(replayed.id) { it.put("state", "ERROR").put("lastHttpStatus", 500) }

        var wakes = 0
        val result = applyReviewedTransferRetries(targets + targets.first(), { store.retryReviewedTransfer(it) }) { wakes++ }
        assertEquals(TransferQueueResult(1, 7, 0, true, false), result)
        assertEquals(1, wakes)
        val reopened = DownloadStore(app, codec)
        val updated = checkNotNull(reopened.get(untouched.id))
        assertEquals("QUEUED", updated.state)
        assertEquals(3L, updated.bytes)
        assertEquals(earliest, updated.json.optLong("earliestStart"))
        assertArrayEquals(byteArrayOf(1, 2, 3), reopened.partial(untouched.id).readBytes())
        assertEquals(anotherQueue.id, reopened.get(moved.id)?.queueGroupId)
        assertEquals("PAUSED", reopened.get(cancelled.id)?.state)
        for (item in listOf(moved, newer, renewed, needsLink, throttled, replayed)) {
            assertEquals("ERROR", reopened.get(item.id)?.state)
        }
        assertEquals(earliest, reopened.get(throttled.id)?.json?.optLong(DOWNLOAD_SERVER_RETRY_UNTIL))
        assertEquals(TransferQueueResult(0, 8, 0, false, false),
            applyReviewedTransferRetries(targets, { reopened.retryReviewedTransfer(it) }) { wakes++ })
        assertEquals(1, wakes)
    }
}
