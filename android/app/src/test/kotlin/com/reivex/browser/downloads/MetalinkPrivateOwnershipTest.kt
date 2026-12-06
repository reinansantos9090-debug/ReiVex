package com.reivex.browser.downloads

import android.app.Application
import android.net.Uri
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MetalinkPrivateOwnershipTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private val sources = listOf("https://one.example.org/sample.mp4", "https://two.example.net/sample.mp4")
    private val input = byteArrayOf(1, 2, 3, 4)
    private val table = requireNotNull(MetalinkPieceTable.create(4, 2, "SHA-256",
        listOf(sha(input.copyOfRange(0, 2)), sha(input.copyOfRange(2, 4)))))
    private val reference = requireNotNull(MetalinkPieceReference.bind(table, 4, "SHA-256", sha(input)))

    private fun store() = DownloadStore(context, object : DownloadSecretCodec {
        override fun encrypt(text: String) = "fixture:" + text
        override fun decrypt(text: String) = text.removePrefix("fixture:")
    })

    private suspend fun queued(store: DownloadStore, destination: String = "") = store.enqueue(
        sources[0], "sample.mp4", destination, sha(input), "SHA-256", emptyMap(),
        detectedSize = 4, metalinkSources = sources, metalinkDeclaredSize = 4,
        metalinkPieceReference = reference, recordQueueActivity = false,
    )

    @Test fun optsIntoOnlyReviewedHttpsWithPrivateDefaultDestination() = runBlocking<Unit> {
        val store = store()
        val item = queued(store)
        val secret = store.secret(item)
        assertFalse(DownloadAdvancedPreferences(context).enabled(AdvancedDownloadFlag.VERIFIED_METALINK))
        assertNotNull(MetalinkVerifiedDownloadRuntime.plan(item, secret))
        assertNull(MetalinkVerifiedDownloadRuntime.plan(
            DownloadItem(JSONObject(item.json.toString()).put("destination", "content://fixture/tree/1")), secret))
        assertNull(MetalinkVerifiedDownloadRuntime.plan(item,
            JSONObject(secret.toString()).put("metalinkSources", org.json.JSONArray(listOf(sources[0], "http://two.example.net/sample.mp4")))))
        assertNull(MetalinkVerifiedDownloadRuntime.plan(item, JSONObject(secret.toString()).put("browserProfileBound", true)))
    }

    @Test fun oldPartialIsNeverTakenOverByVerifiedPath() = runBlocking<Unit> {
        val store = store()
        val item = queued(store)
        val old = store.partial(item.id).apply { writeBytes(input) }
        val claimed = requireNotNull(store.claimPending(item.id, System.currentTimeMillis()))
        assertNull(MetalinkVerifiedDownloadRuntime.reserve(store, claimed))
        assertFalse(store.verifiedMetalinkFile(item.id).exists())
        assertFalse(requireNotNull(store.get(item.id)).json.hasVerifiedMetalinkOutput())
        assertArrayEquals(input, old.readBytes())
    }

    @Test fun verifiedPartialIsUnavailableToPlayerAndCancelOnlyCleansTheOwnedPath() = runBlocking<Unit> {
        val store = store()
        val item = queued(store)
        val claimed = requireNotNull(store.claimPending(item.id, System.currentTimeMillis()))
        val selection = requireNotNull(MetalinkVerifiedDownloadRuntime.reserve(store, claimed))
        assertEquals(selection.generation, selection.json.verifiedMetalinkOwnerGeneration())
        val partial = store.verifiedMetalinkFile(item.id).apply { writeBytes(input) }
        assertEquals(partial, DownloadTransferFile(context, store, item.id).legacyFile)
        assertFalse(isProgressiveMediaCandidate(selection))
        val provider = Robolectric.buildContentProvider(DownloadProvider::class.java).create().get()
        val uri = Uri.parse("content://${context.packageName}.downloads/${item.id}/sample.mp4")
        assertThrows(FileNotFoundException::class.java) { provider.openFile(uri, "r") }
        store.control(item.id, "pause")
        assertThrows(IllegalArgumentException::class.java) {
            store.updateSource(item.id, "https://other.example.org/alternate.mp4", emptyMap(), sha(input), "SHA-256", "")
        }
        val old = store.partial(item.id).apply { writeBytes(input) }
        store.control(item.id, "cancel")
        assertFalse(partial.exists())
        assertTrue(requireNotNull(store.get(item.id)).json.hasVerifiedMetalinkOutput())
        assertArrayEquals(input, old.readBytes())
        store.forget(item.id)
        assertArrayEquals(input, old.readBytes())
    }
}
