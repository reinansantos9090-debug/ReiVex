package com.reivex.browser.downloads

import android.app.Application
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class InterruptedDownloadRecoveryTest {
    private val codec = object : DownloadSecretCodec {
        private val records = ConcurrentHashMap<String, String>()
        override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
        override fun decrypt(text: String) = checkNotNull(records[text])
    }

    private suspend fun DownloadStore.enqueueInterrupted(name: String, status: String = "DOWNLOADING"): DownloadItem {
        val item = enqueue("https://example.test/$name", name, "", "", "SHA-256", emptyMap())
        claimPending(item.id, System.currentTimeMillis())
        return mutate(item.id) {
            it.put("state", status).put("bytes", 3L).put("nextAttempt", 123L)
        }
    }

    @Test fun userPauseAfterListingAndBeforeRecoveryIsNeverUndone() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        val item = store.enqueueInterrupted("paused.bin")
        val snapshot = store.all().single { it.id == item.id }
        val partial = store.partial(item.id)
        val received = byteArrayOf(11, 22, 33)
        partial.writeBytes(received)

        val uiStore = DownloadStore(app, codec)
        uiStore.control(item.id, "pause")
        val paused = checkNotNull(uiStore.get(item.id))
        assertEquals("PAUSED", paused.state)
        assertFalse(store.recoverInterruptedTransfer(snapshot))
        assertEquals(paused.json.toString(), uiStore.get(item.id)?.json?.toString())
        assertArrayEquals(received, partial.readBytes())
    }

    @Test fun changedGenerationSourceCleanupAndDeletedRowInvalidateSnapshot() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        val wrongGeneration = store.enqueueInterrupted("generation.bin")
        val wrongSignature = store.enqueueInterrupted("source.bin")
        val cleanup = store.enqueueInterrupted("cleanup.bin")
        val removed = store.enqueueInterrupted("removed.bin")
        val uiStore = DownloadStore(app, codec)
        uiStore.mutate(wrongGeneration.id) { it.put("generation", wrongGeneration.generation + 1) }
        uiStore.mutate(wrongSignature.id) { it.put("signature", "different-source") }
        uiStore.mutate(cleanup.id) { it.put("transferCleanupPending", true) }
        uiStore.control(removed.id, "cancel")
        uiStore.forget(removed.id)

        for (snapshot in listOf(wrongGeneration, wrongSignature, cleanup, removed)) {
            val before = uiStore.get(snapshot.id)?.json?.toString()
            assertFalse(store.recoverInterruptedTransfer(snapshot))
            assertEquals(before, uiStore.get(snapshot.id)?.json?.toString())
        }
    }

    @Test fun matchingInterruptedStatesAreRecoveredOnceWithoutChangingProgress() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        for (state in listOf("DOWNLOADING", "VERIFYING", "SAVING")) {
            val snapshot = store.enqueueInterrupted("$state.bin", state)
            val partial = store.partial(snapshot.id)
            val received = byteArrayOf(11, 22, 33)
            partial.writeBytes(received)
            assertTrue(store.recoverInterruptedTransfer(snapshot))
            val actual = checkNotNull(store.get(snapshot.id))
            val expected = snapshot.json.toString()
            assertEquals(expected, actual.json.put("state", state).toString())
            assertArrayEquals(received, partial.readBytes())
            assertFalse(store.recoverInterruptedTransfer(snapshot))
            assertEquals("QUEUED", store.get(snapshot.id)?.state)
        }
    }
}
