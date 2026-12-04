package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadQueueRecoveryTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun seed(state: String, retryAt: Long, confirmed: Int, nextAttempt: Long = 0L): Pair<DownloadStore,String> {
        val id = java.util.UUID.randomUUID().toString()
        val data = JSONObject().put("id",id).put("name","fixture.zip").put("state",state)
            .put("lastHttpStatus",confirmed).put("nextAttempt",nextAttempt)
            .put(DOWNLOAD_SERVER_RETRY_UNTIL,retryAt)
        ReiVexDownloadsDatabase(app).use { db ->
            db.transaction { connection ->
                connection.insertOrThrow("native_downloads",null,ContentValues().apply {
                    put("id",id); put("data",data.toString())
                })
            }
        }
        return DownloadStore(app) to id
    }

    @Test fun onServerWaitBothManualCommandsKeepTheRealQueueRowIntact() {
        val deadline = System.currentTimeMillis() + 60_000
        val (store,id) = seed("ERROR",deadline,429,nextAttempt=deadline)
        for (action in listOf("resume","restart")) {
            assertThrows(DownloadRetryWait::class.java) { store.control(id,action) }
            assertEquals("ERROR",store.get(id)?.state)
            assertEquals(deadline,store.get(id)?.json?.optLong("nextAttempt"))
        }
    }

    @Test fun workerWillNotClaimADownloadBeforeTheServerDeadlineEvenWithoutLocalBackoff() {
        val until = System.currentTimeMillis() + 60_000
        val (store,id) = seed("QUEUED",until,503)
        val queued = checkNotNull(store.get(id))
        assertFalse(downloadQueueEligible(queued.json, until - 1))
        assertNull(store.claimPending(id, until - 1))
        assertEquals("QUEUED",store.get(id)?.state)
        assertTrue(downloadQueueEligible(queued.json, until))
        assertEquals("DOWNLOADING",store.claimPending(id, until)?.state)
    }
}
