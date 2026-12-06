package com.reivex.browser.torrent

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class TorrentPublicReferenceQueueTest {
    @Test fun restoreSkipsLegacyAndChangedReceiptsWithoutTouchingTheQueue() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("reivex.torrents", Context.MODE_PRIVATE)
        val a = "btih:" + "a".repeat(40)
        val b = "btih:" + "b".repeat(40)
        val c = "btih:" + "c".repeat(40)
        val good = UUID.randomUUID().toString()
        val old = UUID.randomUUID().toString()
        val changed = UUID.randomUUID().toString()
        val receipt = "public-torrent-v1|$a"
        fun row(id: String, identity: String, token: String?) = JSONObject()
            .put("id", id).put("title", "PRIVATE-TITLE").put("phase", "PAUSED")
            .put("infoHashes", JSONArray(listOf(identity))).put("done", 17).put("total", 99)
            .put("error", "PRIVATE-TRACKER").put("publicReferenceReceipt", token)
        val raw = JSONArray(listOf(row(good, a, receipt), row(old, b, null), row(changed, c, receipt))).toString()
        assertTrue(prefs.edit().putString("jobs", raw).commit())
        val queue = TorrentQueue(app, scheduleWork = { error("Export must not schedule work.") })
        assertEquals(3, queue.jobs.value.size)
        assertNull(queue.jobs.value.single { it.id == old }.publicReference())
        assertNull(queue.jobs.value.single { it.id == changed }.publicReference())
        val snapshot = queue.jobs.value
        val output = queue.publicReferencesForExport(mapOf(good to receipt))?.decodeToString()
        assertEquals("ReiVex-Public-Torrent-References/1\n$a\n", output)
        assertNull(queue.publicReferencesForExport(mapOf(good to receipt, old to receipt)))
        assertNull(queue.publicReferencesForExport(mapOf(changed to receipt)))
        assertEquals(raw, prefs.getString("jobs", null))
        assertEquals(snapshot, queue.jobs.value)
    }

    @Test fun manualSafImportPersistsProofWithTaskAndExportNeedsNoDescriptorAccess() = runBlocking {
        assumeTrue(System.getenv("REIVEX_TORRENT_QUEUE_SMOKE") == "1")
        val app = RuntimeEnvironment.getApplication()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(app, scheduleWork = { scheduled += it })
        val documents = shadowOf(app.contentResolver)
        val uri = Uri.parse("content://synthetic-test/public-torrent")
        val prefix = "d8:announce22:https://x.test/secret!4:infod6:lengthi1e4:name1:a12:piece lengthi16384e6:pieces20:"
        val fixture = prefix.encodeToByteArray() + MessageDigest.getInstance("SHA-1").digest(byteArrayOf(97)) +
            "7:privatei0eee".encodeToByteArray()
        documents.registerInputStream(uri, ByteArrayInputStream(fixture))
        val id = queue.enqueueDocument(uri)
        assertEquals(listOf(id), scheduled)
        val reopened = TorrentQueue(app, scheduleWork = { error("Export must not schedule work.") })
        val job = reopened.jobs.value.single()
        assertEquals(id, job.id)
        val receipt = requireNotNull(job.publicReference())
        val stage = File(app.noBackupFilesDir, "reivex-torrents/$id/source")
        assertTrue(stage.delete()) // Proves export does not reopen the private descriptor.
        val result = reopened.publicReferencesForExport(mapOf(id to receipt.stored))
        assertNotNull(result)
        assertEquals("ReiVex-Public-Torrent-References/1\n${job.identities.single().storedValue()}\n",
            result?.decodeToString())
        assertEquals(listOf(id), scheduled)
    }
}
