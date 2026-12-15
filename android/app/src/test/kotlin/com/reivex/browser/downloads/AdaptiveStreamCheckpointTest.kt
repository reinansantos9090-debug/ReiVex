package com.reivex.browser.downloads

import android.app.Application
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
class AdaptiveStreamCheckpointTest {
    private val codec = object : DownloadSecretCodec {
        private val records = ConcurrentHashMap<String, String>()
        override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
        override fun decrypt(text: String) = checkNotNull(records[text])
    }

    private suspend fun activeStore(name: String): Pair<DownloadStore, DownloadItem> {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        val queued = store.enqueue("https://cdn.example/$name.mpd", "$name.mp4", "", "", "SHA-256", emptyMap())
        val claimed = store.claimPending(queued.id, System.currentTimeMillis())
        return store to requireNotNull(claimed)
    }

    @Test fun resumesAfterTheLastFsyncedPartAndNeverReusesTheInterruptedPart() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val (store, item) = activeStore("resume")
        val target = DownloadTransferFile(app, store, item.id)
        val fingerprint = "a".repeat(64)
        val first = AdaptiveStreamAssembly(app, store, item.id, target, StreamOutputFormat.MP4, hls = false)

        val interrupted = runCatching {
            first.assemble(60.0, fingerprint, listOf(3)) { _, checkpoint ->
                checkpoint.stageTrack(0, 3) { part, output ->
                    if (part == 1) throw IOException("simulated connection interruption")
                    output.write(byteArrayOf(11, 12, 13))
                }
                emptyList()
            }
        }.exceptionOrNull()
        assertTrue(interrupted is IOException)
        val saved = requireNotNull(store.get(item.id))
        val savedTrack = saved.json.getJSONObject("adaptiveStage").getJSONArray("tracks").getJSONObject(0)
        assertEquals(1, savedTrack.getInt("nextPart"))
        assertEquals(3L, savedTrack.getLong("bytes"))
        assertFalse(saved.json.getJSONObject("adaptiveStage").toString().contains("cdn.example"))
        // Simulate a process death after a segment reached disk but before the DB
        // checkpoint committed. The next attempt must trim these unconfirmed bytes.
        java.io.File(store.directory, ".adaptive-${item.id}/track-0.part")
            .appendBytes(byteArrayOf(99, 98))

        val calls = mutableListOf<Int>()
        val resumed = AdaptiveStreamAssembly(app, store, item.id, target, StreamOutputFormat.MP4, hls = false)
        val interruptedAgain = runCatching {
            resumed.assemble(60.0, fingerprint, listOf(3)) { _, checkpoint ->
                val file = checkpoint.stageTrack(0, 3) { part, output ->
                    calls += part
                    output.write(byteArrayOf((part + 20).toByte(), 1, 2))
                }
                assertArrayEquals(
                    byteArrayOf(11, 12, 13, 21, 1, 2, 22, 1, 2),
                    file.readBytes(),
                )
                throw IOException("stop before mux")
            }
        }.exceptionOrNull()
        assertTrue(interruptedAgain is IOException)
        assertEquals(listOf(1, 2), calls)
        store.control(item.id, "cancel")
        assertFalse(java.io.File(store.directory, ".adaptive-${item.id}").exists())
        assertFalse(requireNotNull(store.get(item.id)).json.has("adaptiveStage"))
    }

    @Test fun removesCancelledAdaptiveStagingAfterProcessDeath() = runBlocking {
        val (store, item) = activeStore("abandoned-cancel")
        val stageDirectory = java.io.File(store.directory, ".adaptive-${item.id}")
        assertTrue(stageDirectory.mkdirs())
        java.io.File(stageDirectory, "track-0.part").writeBytes(byteArrayOf(1, 2, 3, 4))
        store.mutate(item.id) { row ->
            row.put("state", "CANCELLED")
                .put("transferCleanupPending", true)
                .put("adaptiveStage", JSONObject()
                    .put("fingerprint", "d".repeat(64))
                    .put("generation", item.generation))
        }

        // This is the same reconciliation called during app startup, after the
        // process that owned the transfer has already disappeared.
        store.cleanupCancelledTransfer(item.id)

        val after = requireNotNull(store.get(item.id))
        assertEquals("CANCELLED", after.state)
        assertFalse(stageDirectory.exists())
        assertFalse(after.json.has("adaptiveStage"))
        assertFalse(after.json.optBoolean("transferCleanupPending"))
    }

    @Test fun changedManifestFingerprintStartsEveryTrackFromZero() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val (store, item) = activeStore("fingerprint")
        val target = DownloadTransferFile(app, store, item.id)
        val firstFingerprint = "b".repeat(64)
        val first = AdaptiveStreamAssembly(app, store, item.id, target, StreamOutputFormat.MP4, hls = true)

        runCatching {
            first.assemble(120.0, firstFingerprint, listOf(2)) { _, checkpoint ->
                checkpoint.stageTrack(0, 2) { part, output ->
                    if (part == 1) throw IOException("simulated interruption")
                    output.write(byteArrayOf(1, 2, 3, 4))
                }
                emptyList()
            }
        }
        val changedFingerprint = "c".repeat(64)
        val calls = mutableListOf<Int>()
        val restarted = AdaptiveStreamAssembly(app, store, item.id, target, StreamOutputFormat.MP4, hls = true)
        val stop = runCatching {
            restarted.assemble(120.0, changedFingerprint, listOf(2)) { _, checkpoint ->
                val file = checkpoint.stageTrack(0, 2) { part, output ->
                    calls += part
                    output.write(byteArrayOf((part + 5).toByte(), 6))
                }
                assertArrayEquals(byteArrayOf(5, 6, 6, 6), file.readBytes())
                throw IOException("stop before mux")
            }
        }.exceptionOrNull()
        assertTrue(stop is IOException)
        assertEquals(listOf(0, 1), calls)
        val saved = requireNotNull(store.get(item.id))
        assertEquals(changedFingerprint, saved.json.getJSONObject("adaptiveStage").getString("fingerprint"))
        store.control(item.id, "cancel")
        assertFalse(java.io.File(store.directory, ".adaptive-${item.id}").exists())
    }
}
