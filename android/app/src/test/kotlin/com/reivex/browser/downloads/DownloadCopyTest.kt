package com.reivex.browser.downloads

import android.app.Application
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadCopyTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val codec = object : DownloadSecretCodec {
        override fun encrypt(text: String) = "test:" + text
        override fun decrypt(text: String) = text.removePrefix("test:")
    }
    private val url = "https://example.org/audio.mp3"
    private val hash = "a".repeat(64)

    @Test fun createsDistinctPausedTaskWithoutModifyingOriginalOrDedup() = runBlocking {
        val store = DownloadStore(app, codec)
        val initial = store.enqueue(url, "audio.mp3", "", hash, "SHA-256", emptyMap(), initialPaused = true)
        val group = store.createDownloadQueue("Favoritos")
        store.assignDownloadQueue(initial.id, group.id)
        store.setIndividualConnections(initial.id, 4)
        store.setIndividualRate(initial.id, 512)
        store.setQueuePriority(initial.id, true)
        val original = store.mutate(initial.id) {
            it.put("bytes", 320L).put("transferUri", "content://example.org/partial")
                .put("attempts", 2).put("output", "content://example.org/finished")
        }
        val copy = store.duplicatePaused(original)
        assertNotEquals(original.id, copy.id)
        assertNotEquals(original.name, copy.name)
        assertTrue(copy.name.endsWith(".mp3"))
        assertEquals("PAUSED", copy.state)
        assertEquals(0L, copy.bytes)
        assertEquals(-1L, copy.total)
        assertEquals(group.id, copy.queueGroupId)
        assertEquals(4, copy.json.optInt(DOWNLOAD_ITEM_CONNECTIONS))
        assertEquals(512, copy.json.optInt(DOWNLOAD_ITEM_RATE))
        assertEquals(1, copy.json.optInt("priority"))
        assertEquals(hash, copy.json.optString("expectedHash"))
        assertFalse(copy.json.has("output"))
        assertFalse(copy.json.has("transferUri"))
        assertFalse(copy.json.has("attempts"))
        assertEquals(0, store.secret(copy).getJSONObject("headers").length())
        assertNull(store.claimPending(copy.id, Long.MAX_VALUE))
        assertEquals(original.id, store.existingForUrl(url)?.id)
        assertEquals(320L, store.get(original.id)?.bytes)
        store.mutate(original.id) { it.put("state", "CANCELLED") }
        assertNull(store.existingForUrl(url))
        assertEquals("PAUSED", store.get(copy.id)?.state)
    }

    @Test fun refusesCredentialAndSessionBearingSources() = runBlocking {
        val store = DownloadStore(app, codec)
        val guarded = listOf(
            store.enqueue(url, "private.mp3", "", "", "SHA-256", mapOf("Authorization" to "Bearer test")),
            store.enqueue(url, "browser.mp3", "", "", "SHA-256", emptyMap(), sessionWorkspaceId = DEFAULT_BROWSER_PROFILE_ID),
            store.enqueue("$url?token=test", "signed.mp3", "", "", "SHA-256", emptyMap()),
            store.enqueue("https://example.org/other.mp3", "mirror.mp3", "", hash, "SHA-256", emptyMap(),
                metalinkSources = listOf("https://example.org/other.mp3")),
        )
        guarded.forEach { candidate ->
            try {
                store.duplicatePaused(candidate)
                fail("Copy should have been rejected")
            } catch (_: IllegalArgumentException) {
                assertFalse(store.get(candidate.id)!!.json.optBoolean(DOWNLOAD_EXPLICIT_COPY))
            }
        }
        assertEquals(guarded.size, store.all().size)
    }

    @Test fun explicitCopyCannotBeReboundToBrowserOrCredentialHeaders() = runBlocking {
        val store = DownloadStore(app, codec)
        val original = store.enqueue(url, "audio.mp3", "", hash, "SHA-256", emptyMap(), initialPaused = true)
        val copied = store.duplicatePaused(original)
        val replacement = "https://example.org/alternative.mp3"
        assertThrows(IllegalArgumentException::class.java) {
            store.updateSource(copied.id, replacement, emptyMap(), hash, "SHA-256", "",
                selectedTask = copied, sessionWorkspaceId = DEFAULT_BROWSER_PROFILE_ID)
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.updateSource(copied.id, replacement, mapOf("Cookie" to "test=value"), hash, "SHA-256", "",
                selectedTask = copied)
        }
        assertEquals("PAUSED", store.get(copied.id)?.state)
        assertEquals(url, store.secret(requireNotNull(store.get(copied.id))).getString("url"))
        assertEquals(original.id, store.existingForUrl(url)?.id)
    }

    @Test fun completionTimeIsPersistedOnlyWhenPublishingTheOutput() = runBlocking {
        val store = DownloadStore(app, codec)
        val previous = store.enqueue("https://example.test/old.bin", "old.bin", "", "", "SHA-256", emptyMap())
        store.mutate(previous.id) { it.put("state", "COMPLETE") }
        assertNull(store.get(previous.id)!!.completedAtEpochMillis)

        val current = store.enqueue("https://example.test/new.bin", "new.bin", "", "", "SHA-256", emptyMap())
        assertNull(store.get(current.id)!!.completedAtEpochMillis)
        store.mutate(current.id) { it.put("state", "SAVING") }
        val before = System.currentTimeMillis()
        store.complete(current.id, android.net.Uri.parse("content://example.test/new.bin"), finalBytes = 150L)
        val verified = DownloadStore(app, codec).get(current.id)!!
        assertEquals("COMPLETE", verified.state)
        assertEquals(150L, verified.bytes)
        assertTrue(verified.completedAtEpochMillis!! in before..System.currentTimeMillis())
    }

    @Test fun copyNameKeepsExtensionAndBoundsLength() {
        val first = downloadCopyFilename("a".repeat(198) + ".mp4", "12345678-test")
        val second = downloadCopyFilename("a".repeat(198) + ".mp4", "98765432-test")
        assertEquals(200, first.length)
        assertTrue(first.endsWith(".mp4"))
        assertNotEquals(first, second)
    }
}
