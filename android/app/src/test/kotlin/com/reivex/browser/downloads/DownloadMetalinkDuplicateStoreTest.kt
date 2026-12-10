package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadMetalinkDuplicateStoreTest {
    private val primary = "https://origin.example/file.bin"
    private val mirror = "https://mirror.example/file.bin"
    private val hash = "a".repeat(64)
    private fun store() = DownloadStore(RuntimeEnvironment.getApplication(), object : DownloadSecretCodec {
        override fun encrypt(text: String) = text
        override fun decrypt(text: String) = text
    })
    private suspend fun DownloadStore.manifest() = enqueue(
        primary, "file.bin", "", hash, "SHA-256", emptyMap(),
        detectedSize = 4L, detectedExact = true, initialQueueStart = 123456L, recordQueueActivity = false,
        metalinkSources = MetalinkSourceSelection(listOf(primary, mirror),
            checkNotNull(MetalinkPieces.create(4L, 2L, "SHA-256", listOf(hash, hash)))),
    )
    private suspend fun DownloadStore.externalShare() = enqueue(
        primary, "other.bin", "", "", "SHA-256", mapOf("User-Agent" to "ExternalFixture"),
        externalInitialGet = true, recordQueueActivity = false,
    )

    @Test fun repeatSharePreservesWaitingManifestAndItsVerifiedPrefix() = runBlocking {
        val store = store()
        val item = store.manifest()
        store.mutate(item.id) {
            it.put("state", "WAITING").put("attempts", 3).put("nextAttempt", 987654L)
                .put("lastHttpStatus", 503).put(DOWNLOAD_SERVER_RETRY_UNTIL, 987654L)
                .put("bytes", 2L).put("generation", 3L)
                .put("metalinkMirrorIndex", 1).put("metalinkFallbackAttempts", 1).put(METALINK_RECHECK_PREFIX, true)
        }
        val before = checkNotNull(store.get(item.id))
        val after = store.externalShare()
        assertEquals(item.id, after.id)
        for (key in listOf("secret", "expectedHash", "hashType", "state", "bytes", "generation",
            "earliestStart", "nextAttempt", "attempts", DOWNLOAD_SERVER_RETRY_UNTIL, "metalinkMirrorIndex",
            "metalinkFallbackAttempts", METALINK_RECHECK_PREFIX)) {
            assertEquals(key, before.json.get(key), after.json.get(key))
        }
        assertFalse(after.json.has(DOWNLOAD_EXTERNAL_INITIAL_GET))
        val secret = store.secret(after)
        assertEquals(mirror, secret.getJSONArray("metalinkSources").getString(1))
        assertTrue(secret.has(METALINK_PIECES))
    }

    @Test fun externalShareDoesNotApplyRawTransferPolicyToUnstartedManifest() = runBlocking {
        val store = store()
        val manifest = store.manifest()
        val after = store.externalShare()
        assertEquals(manifest.id, after.id)
        assertEquals(manifest.json.getString("secret"), after.json.getString("secret"))
        assertFalse(after.json.has(DOWNLOAD_EXTERNAL_INITIAL_GET))
    }

    @Test fun manifestDoesNotSilentlyReplaceExistingOrdinaryDownload() = runBlocking {
        val store = store()
        val ordinary = store.enqueue(primary, "file.bin", "", "", "SHA-256", emptyMap(),
            initialPaused = true, recordQueueActivity = false)
        val after = store.manifest()
        assertEquals(ordinary.id, after.id)
        assertEquals("PAUSED", after.state)
        assertEquals("", after.json.getString("expectedHash"))
        assertEquals(ordinary.json.getString("secret"), after.json.getString("secret"))
        assertFalse(store.secret(after).has("metalinkSources"))
    }
}
