package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadStorageCapacityQueueTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val codec = object : DownloadSecretCodec {
        override fun encrypt(text: String) = "fixture:" + text
        override fun decrypt(text: String) = text.removePrefix("fixture:")
    }
    private val now = 1_000_000L

    @Test fun dueHoldMustConfirmRoomBeforeClaimAndPreservesServerDeadline() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val item = store.enqueue("https://example.org/cap.bin", "cap.bin", "", "", "SHA-256", emptyMap(),
            initialPaused = true, recordQueueActivity = false)
        val held = store.mutate(item.id) { row ->
            row.put("state", "WAITING").put("bytes", 1_234L).put("attempts", 4)
                .put("lastHttpStatus", 503).put(DOWNLOAD_SERVER_RETRY_UNTIL, now + 120_000L)
            row.setCapacityQueueHold(DownloadStorageCapacityHold.create(knownCapacityBinding(row)!!, 32_000, now))
        }
        assertEquals(now + 120_000L, downloadQueueNextAt(held.json, now))
        assertEquals(now + 120_000L, downloadQueueWakeIdentity(held.json))
        assertNull(store.claimPending(item.id, now + 120_000L))
        val reopened = DownloadStore(context, codec)
        var reads = 0
        val stillLow = refreshDownloadCapacityHolds(reopened, reopened.all(), now + 60_000L) {
            reads++
            null
        }.single { it.id == item.id }
        assertEquals(1, reads)
        assertEquals(now + 120_000L, stillLow.json.capacityQueueHold()?.nextCheckAtMillis)
        assertEquals(4, stillLow.json.optInt("attempts"))
        assertEquals(1_234L, stillLow.bytes)
        val ready = refreshDownloadCapacityHolds(reopened, reopened.all(), now + 120_000L) { 32_000 }
            .single { it.id == item.id }
        assertNull(ready.json.capacityQueueHold())
        assertEquals(4, ready.json.optInt("attempts"))
        assertNotNull(reopened.claimPending(item.id, now + 120_000L))
    }

    @Test fun pausedRowsAndChangedGenerationOrDestinationNeverClaimTheOldHold() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val item = store.enqueue("https://example.org/other.bin", "other.bin", "", "", "SHA-256", emptyMap(),
            initialPaused = true, recordQueueActivity = false)
        val held = store.mutate(item.id) { row ->
            row.setCapacityQueueHold(DownloadStorageCapacityHold.create(knownCapacityBinding(row)!!, 1_000, now))
        }
        refreshDownloadCapacityHolds(store, store.all(), now + 90_000L) { error("Paused hold must not poll") }
        assertNotNull(store.get(item.id)?.json?.capacityQueueHold())
        for (changed in listOf(
            JSONObject(held.json.toString()).put("destination", "content://documents/tree/other"),
            JSONObject(held.json.toString()).put("generation", held.generation + 1),
            JSONObject(held.json.toString()).put("transferUri", "content://media/external/downloads/4"),
            JSONObject(held.json.toString()).put("hls", true),
        )) assertNull(changed.capacityQueueHold())
    }

    @Test fun replacementLinkClearsOldCapacityThresholdBeforeGenerationChanges() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val item = store.enqueue("https://example.org/big.bin", "big.bin", "", "", "SHA-256", emptyMap(),
            initialPaused = true, recordQueueActivity = false)
        store.mutate(item.id) { row ->
            row.setCapacityQueueHold(DownloadStorageCapacityHold.create(knownCapacityBinding(row)!!, Long.MAX_VALUE, now))
        }
        store.updateSource(item.id, "https://example.org/small.bin", emptyMap(), "", "SHA-256", "")
        val changed = requireNotNull(store.get(item.id))
        assertEquals(item.generation, changed.generation)
        assertTrue(changed.json.optBoolean("restart"))
        assertNull(changed.json.capacityQueueHold())
        assertNotNull(store.claimPending(item.id, now + 1L))
    }

    @Test fun deletingHeldRecordWhileMeasuringDoesNotAbortOtherDownloads() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val held = store.enqueue("https://example.org/held.bin", "held.bin", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        val other = store.enqueue("https://example.org/other.bin", "other.bin", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        store.mutate(held.id) { row ->
            row.put("state", "WAITING")
            row.setCapacityQueueHold(DownloadStorageCapacityHold.create(knownCapacityBinding(row)!!, 1_000, now))
        }
        val refreshed = refreshDownloadCapacityHolds(store, store.all(), now + 60_000L) {
            store.control(held.id, "cancel")
            store.forget(held.id)
            0L
        }
        assertNull(store.get(held.id))
        assertEquals(listOf(other.id), refreshed.map { it.id })
        assertNotNull(store.claimPending(other.id, now + 60_000L))
    }

    @Test fun spaceThresholdSaturatesAndClockRollbackRequestsImmediateMeasurement() {
        val binding = DownloadStorageCapacityHold.Binding(0L, DownloadStorageCapacityHold.Volume.PRIVATE, "a".repeat(64))
        val hold = DownloadStorageCapacityHold.create(binding, Long.MAX_VALUE, now)
        assertEquals(Long.MAX_VALUE, DownloadStorageCapacityHold.requiredFreeBytes(Long.MAX_VALUE, 10))
        assertEquals(60_000L, hold.delayUntilCheck(now))
        assertEquals(0L, hold.delayUntilCheck(now - 1_000_000L))
        assertNotNull(hold.afterCheck(now, null))
        assertNotNull(hold.afterCheck(now, Long.MAX_VALUE - 1))
        assertNull(hold.afterCheck(now, Long.MAX_VALUE))
    }
}
