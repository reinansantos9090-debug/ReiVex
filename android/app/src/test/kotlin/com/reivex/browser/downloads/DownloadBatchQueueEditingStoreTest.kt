package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class DownloadBatchQueueEditingStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = DownloadStore(app, object : DownloadSecretCodec {
        override fun encrypt(text: String) = text
        override fun decrypt(text: String) = text
    })
    private val now = 1_700_000_000_000L

    @Test fun editChangesSixFieldsOnEligibleRowsButPreservesStagedAndActiveRows() = runBlocking {
        val targetQueue = store.createDownloadQueue("Outra fila")
        val future = now + 20_000L
        val eligible = add("eligible")
        store.mutate(eligible.id) { it.put("destination", "content://old/pending").put("nextAttempt", future + 2) }
        val involved = add("staged")
        store.partial(involved.id).writeText("não mover")
        store.mutate(involved.id) { it.put("destination", "content://old/staged").put("bytes", 9) }
        val active = add("active")
        val selected = listOf(eligible, involved, active).map { DownloadBatchEditTarget.of(checkNotNull(store.get(it.id))) }
        store.mutate(active.id) { it.put("state", "DOWNLOADING") }

        val edit = DownloadBatchEdit(
            destination = "", priority = DownloadQueuePriority.MAXIMUM, rateKiB = 256,
            connections = 2, earliestStart = future, queueId = targetQueue.id,
        )
        assertEquals(DownloadBatchEditResult(1, 0, 2), store.editQueuedDownloads(selected, edit, now))
        val updated = checkNotNull(store.get(eligible.id))
        assertEquals("", updated.json.optString("destination"))
        assertEquals(2, updated.json.optInt("priority"))
        assertEquals(256, updated.json.optInt(DOWNLOAD_ITEM_RATE))
        assertEquals(2, updated.json.optInt(DOWNLOAD_ITEM_CONNECTIONS))
        assertEquals(future, updated.json.optLong("earliestStart"))
        assertEquals(future + 2, updated.json.optLong("nextAttempt"))
        assertEquals(targetQueue.id, updated.queueGroupId)
        assertEquals(eligible.generation, updated.generation)
        assertEquals("QUEUED", updated.state)
        assertEquals(9L, store.get(involved.id)?.bytes)
        assertEquals("content://old/staged", store.get(involved.id)?.json?.optString("destination"))
        assertEquals("não mover", store.partial(involved.id).readText())
        assertEquals("DOWNLOADING", store.get(active.id)?.state)
    }

    @Test fun folderChangePreservesUncheckpointedPartButOtherEditsStillWork() = runBlocking {
        val staged = add("uncheckpointed")
        val previousFolder = "content://old/uncheckpointed"
        store.mutate(staged.id) { it.put("destination", previousFolder) }
        store.partial(staged.id).writeText("written before checkpoint")
        val target = DownloadBatchEditTarget.of(checkNotNull(store.get(staged.id)))
        assertEquals(DownloadBatchEditResult(0, 0, 1),
            store.editQueuedDownloads(listOf(target), DownloadBatchEdit(destination = ""), now))
        assertEquals(previousFolder, store.get(staged.id)?.json?.optString("destination"))
        assertEquals(0L, store.get(staged.id)?.bytes)
        assertEquals(DownloadBatchEditResult(1, 0, 0),
            store.editQueuedDownloads(listOf(target), DownloadBatchEdit(priority = DownloadQueuePriority.HIGH), now))
        assertEquals("written before checkpoint", store.partial(staged.id).readText())
    }

    @Test fun staleIdentityCannotBatchEditALaterGenerationAndUnchangedIsReported() = runBlocking {
        val first = add("first")
        val stable = add("stable")
        val targets = listOf(first, stable).map(DownloadBatchEditTarget::of)
        store.mutate(first.id) { it.put("generation", 10L) }
        assertEquals(DownloadBatchEditResult(0, 1, 1),
            store.editQueuedDownloads(targets, DownloadBatchEdit(priority = DownloadQueuePriority.STANDARD), now))
        assertEquals(10L, store.get(first.id)?.generation)
    }

    @Test fun manualOrderKeepsAdmissionGatesAndOtherPrioritiesUntouched() = runBlocking {
        val first = add("first")
        val second = add("second")
        val forced = add("forced")
        val later = add("later")
        val high = add("high")
        val another = add("another")
        val secondQueue = store.createDownloadQueue("Segunda fila")
        listOf(first, second, forced, later, high, another).forEachIndexed { index, item ->
            store.mutate(item.id) { it.put(DOWNLOAD_QUEUE_ADDED_AT, (index + 1) * 10) }
        }
        store.mutate(forced.id) { it.put(DOWNLOAD_PREFER_NEXT, true) }
        store.mutate(later.id) { it.put("earliestStart", now + 100) }
        store.setQueuePriority(high.id, DownloadQueuePriority.HIGH)
        store.assignDownloadQueue(another.id, secondQueue.id)
        assertTrue(store.reorderQueuedDownload(DownloadBatchEditTarget.of(checkNotNull(store.get(second.id))), DownloadQueueMove.FIRST))
        val result = chooseDownloadQueueAdmissions(store.all(), store.downloadQueues(), emptyMap(), 5, now).map { it.id }
        assertEquals(listOf(forced.id, high.id, second.id, first.id, another.id), result)
        assertEquals(50L, store.get(high.id)?.json?.optLong(DOWNLOAD_QUEUE_ADDED_AT))
        assertEquals(60L, store.get(another.id)?.json?.optLong(DOWNLOAD_QUEUE_ADDED_AT))
        assertEquals(now + 100, store.get(later.id)?.json?.optLong("earliestStart"))
    }

    @Test fun tiesAndBoundaryMovesKeepSlotOrderingAndPeersStable() {
        val slots = listOf("a", "b", "c").map { it to DownloadQueueOrderSlot(50L, 0L) } +
            listOf("d" to DownloadQueueOrderSlot(100L, 0L))
        val edits = manuallyReorderDownloadSlots(slots, "b", DownloadQueueMove.DOWN)
        assertEquals(listOf("a", "c", "b"), edits.map { it.id })
        assertEquals(listOf(1L, 2L, 3L), edits.map { it.slot.tie })
        assertTrue(manuallyReorderDownloadSlots(slots, "a", DownloadQueueMove.FIRST).isEmpty())
        assertEquals(listOf("b", "c", "d", "a"), manuallyReorderDownloadSlots(slots, "a", DownloadQueueMove.LAST).map { it.id })
    }

    private suspend fun add(label: String): DownloadItem = store.enqueue(
        "https://example.test/$label.bin", "$label.bin", "", "", "SHA-256", emptyMap(), recordQueueActivity = false,
    )
}
