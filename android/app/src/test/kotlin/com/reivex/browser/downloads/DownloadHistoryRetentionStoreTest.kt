package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadHistoryRetentionStoreTest {
    private val app = RuntimeEnvironment.getApplication()
    private val database = ReiVexDownloadsDatabase.shared(app)
    private val store = DownloadStore(app)
    private val cutoff = 10_000L

    private fun insert(id: String, data: String) {
        database.transaction { connection ->
            connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                put("id", id)
                put("data", data)
            })
        }
    }

    private fun rawContains(id: String): Boolean = database.read { connection ->
        connection.rawQuery("SELECT 1 FROM native_downloads WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
    }

    private fun completed(date: Any = cutoff - 1): JSONObject =
        JSONObject().put("state", "COMPLETE").put("output", "content://com.example.documents/document/a")
            .put("completedAtEpochMillis", date)

    @Test fun deletesOnlyEligibleDatedRecordsWithoutTouchingOutputOrPartial() {
        val id = "867a76c4-3518-4d84-8b8b-718e3ca18f9e"
        val output = File(app.cacheDir, "keep-published.bin").apply { writeText("published") }
        val partial = store.partial(id).apply { writeText("partial") }
        insert(id, completed().put("output", Uri.fromFile(output).toString()).toString())
        insert("saf", completed().toString())
        val stay = mapOf(
            "recent" to completed(cutoff + 1).toString(),
            "edge" to completed(cutoff).toString(),
            "legacy" to completed().apply { remove("completedAtEpochMillis") }.toString(),
            "badDate" to completed("9999").toString(),
            "failed" to completed().put("state", "ERROR").toString(),
            "paused" to completed().put("state", "PAUSED").toString(),
            "saving" to completed().put("state", "SAVING").toString(),
            "pending" to completed().put("terminalNoticeV1",
                JSONObject().put("revision", 1).put("pending", "SUCCESS")).toString(),
            "badNotice" to completed().put("terminalNoticeV1", JSONObject.NULL).toString(),
            "undo" to completed().put(CompletedDownloadRecordUndoPolicy.TOKEN_KEY, "token").toString(),
            "hidden" to completed().put(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, true).toString(),
            "cleanup" to completed().put("transferCleanupPending", true).toString(),
            "noOutput" to completed().apply { remove("output") }.toString(),
            "invalid" to "{",
        )
        stay.forEach(::insert)

        val page = store.pruneCompletedHistoryPage(cutoff, afterRowId = 0)
        assertEquals(setOf(id, "saf"), page.removedIds.toSet())
        assertEquals(0L, page.nextRowId)
        assertFalse(rawContains(id))
        assertEquals("published", output.readText())
        assertEquals("partial", partial.readText())
        stay.keys.forEach { assertTrue(it, rawContains(it)) }
    }

    @Test fun newInstallOrInvalidPreferenceNeverPrunesHistory() {
        insert("keep-by-default", completed(date = 1L).toString())
        val retention = DownloadHistoryRetention(app)
        assertEquals(0, retention.days())
        assertNull(retention.scanOnePage(500 * 86_400_000L))
        app.getSharedPreferences("download_history_retention_v1", 0).edit()
            .putString("days", "7").commit()
        assertEquals(0, retention.days())
        assertNull(retention.scanOnePage(500 * 86_400_000L))
        assertTrue(rawContains("keep-by-default"))
    }

    @Test fun scansBoundedPagesWithoutStarvingRowsBehindPreservedEntries() {
        repeat(DownloadHistoryRetentionPolicy.PAGE_SIZE) { insert("active-$it", """{"state":"DOWNLOADING"}""") }
        insert("old", completed().toString())
        val first = store.pruneCompletedHistoryPage(cutoff, afterRowId = 0)
        assertTrue(first.removedIds.isEmpty())
        assertTrue(first.nextRowId > 0)
        assertTrue(rawContains("old"))
        val second = store.pruneCompletedHistoryPage(cutoff, afterRowId = first.nextRowId)
        assertEquals(listOf("old"), second.removedIds)
        assertEquals(0L, second.nextRowId)
        assertFalse(rawContains("old"))
    }
}
