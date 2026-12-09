package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadAdvancedQueueScheduleStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun seed(groupId: String): String {
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("name", "arquivo").put("state", "QUEUED")
            .put("bytes", 123L).put(DOWNLOAD_QUEUE_GROUP_ID, groupId)
        ReiVexDownloadsDatabase(app).use { database ->
            database.transaction { db ->
                db.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id)
                    put("data", row.toString())
                })
            }
        }
        return id
    }

    @Test fun silentOneShotPersistsGatesAdmissionAndDisablesOnlyAfterActualCompletion() {
        val store = DownloadStore(app)
        val group = store.createDownloadQueue("Fila nova")
        val configuration = 1_800_000_000_000L
        val start = configuration + 60_000L
        val end = start + 120_000L
        val window = DownloadQueueWindow(127, 480, 720, start, end, strictEnd = true,
            silent = true, disableOnComplete = true, configuredAt = configuration)
        store.setDownloadQueueWindow(group.id, window)
        val existing = seed(group.id)
        val waiting = seed(group.id)
        val restarted = DownloadStore(app)
        fun groups() = restarted.downloadQueues()
        fun state() = groups().single { it.id == group.id }
        assertEquals(window, state().window)
        assertNull(restarted.claimPending(existing, start - 1L))
        val claimed = requireNotNull(restarted.claimPending(existing, start))
        assertTrue(claimed.json.optBoolean(QUEUED_SCHEDULE_SILENT))
        assertEquals(configuration, claimed.json.optLong(QUEUED_SCHEDULE_CONFIGURED_AT))
        assertNull(restarted.claimPending(waiting, end))
        restarted.mutate(existing) {
            it.put("state", "COMPLETE").put("completedAtEpochMillis", start + 10L).put("output", "content://test/download")
        }
        finishCompletedDownloadWindows(restarted, groups(), restarted.all())
        assertEquals(window, state().window)
        assertFalse(state().held)
        restarted.mutate(waiting) { it.put("state", "CANCELLED") }
        finishCompletedDownloadWindows(restarted, groups(), restarted.all())
        assertNull(state().window)
        assertTrue(state().held)
        assertEquals(123L, restarted.get(existing)?.bytes)
        assertNull(restarted.claimPending(seed(group.id), start + 50L))
    }
}
