package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteException
import android.net.Uri
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadTerminalNoticeStoreTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val output = Uri.parse("content://example.test/output")

    @Before fun resetDatabase() {
        app.deleteDatabase("reivex_downloads.db")
    }

    @Test fun onlyTrustedWritesArmANoticeNotHistoricalRowsOrGenericChanges() {
        val store = DownloadStore(app)
        assertNull(store.get(seed("COMPLETE"))?.pendingTerminalNotice())
        assertNull(store.get(seed("ERROR"))?.pendingTerminalNotice())
        val id = seed("DOWNLOADING")
        store.mutate(id) { it.put("state", "ERROR") }
        assertNull(store.get(id)?.pendingTerminalNotice())

        val saving = seed("SAVING")
        store.complete(saving, output, finalBytes = 12L)
        val reopened = DownloadStore(app)
        val completed = checkNotNull(reopened.get(saving))
        val event = checkNotNull(completed.pendingTerminalNotice())
        assertEquals(DownloadTerminalReplayPolicy.Event(saving, 1L, DownloadTerminalReplayPolicy.Outcome.SUCCESS), event)
        assertEquals("COMPLETE", completed.state)
        assertEquals(output.toString(), completed.output)
        assertEquals(12L, completed.bytes)
        assertTrue(checkNotNull(reopened.claimTerminalNotice(event, postingAllowed = true)).alertAfterCommit)
        assertNull(DownloadStore(app).claimTerminalNotice(event, postingAllowed = true))
        assertNull(DownloadStore(app).get(saving)?.pendingTerminalNotice())
    }

    @Test fun newFailureAfterRetryHasFreshNoticeWithUnchangedGenerationAndNoProgressObserver() {
        val store = DownloadStore(app)
        val id = seed("DOWNLOADING")
        val first = store.commitTransferFailure(id) { it.put("state", "ERROR") }
        val firstEvent = checkNotNull(first.pendingTerminalNotice())
        assertEquals(DownloadTerminalReplayPolicy.Outcome.FAILURE, firstEvent.outcome)
        store.control(id, "resume")
        assertEquals("QUEUED", store.get(id)?.state)
        assertNull(store.claimTerminalNotice(firstEvent, postingAllowed = true))
        assertNotNull(store.claimPending(id, now = 1))
        store.commitTransferFailure(id) { it.put("state", "WAITING") }
        assertNull(store.get(id)?.pendingTerminalNotice())
        assertNotNull(store.claimPending(id, now = 2))
        val second = store.commitTransferFailure(id) { it.put("state", "ERROR") }
        val secondEvent = checkNotNull(second.pendingTerminalNotice())
        assertEquals(first.generation, second.generation)
        assertEquals(firstEvent.revision + 1, secondEvent.revision)
        assertNull(DownloadStore(app).claimTerminalNotice(firstEvent, postingAllowed = true))
        assertFalse(checkNotNull(store.claimTerminalNotice(secondEvent, postingAllowed = false)).alertAfterCommit)
        assertNull(DownloadStore(app).claimTerminalNotice(secondEvent, postingAllowed = true))
    }

    @Test fun concurrentStoresCanClaimOneDurableResult() {
        val id = seed("SAVING")
        val store = DownloadStore(app)
        store.complete(id, output)
        val event = checkNotNull(store.get(id)?.pendingTerminalNotice())
        val workers = Executors.newFixedThreadPool(2)
        val gate = CyclicBarrier(2)
        try {
            val futures = List(2) {
                workers.submit<Boolean> {
                    val workerStore = DownloadStore(app)
                    gate.await(8, TimeUnit.SECONDS)
                    workerStore.claimTerminalNotice(event, postingAllowed = true)?.alertAfterCommit == true
                }
            }
            assertEquals(1, futures.count { it.get(10, TimeUnit.SECONDS) })
            assertNull(DownloadStore(app).claimTerminalNotice(event, postingAllowed = true))
        } finally {
            workers.shutdownNow()
        }
    }

    @Test fun queueDrainRequiresATrustedSuccessAndConsumesOneAlertAcrossPublishers() {
        val store = DownloadStore(app)
        val older = seed("SAVING")
        val newer = seed("SAVING")
        // The rows may be published in reverse order or by separate processes.
        store.complete(older, output)
        store.complete(newer, output)
        val oldEvent = checkNotNull(store.get(older)?.pendingTerminalNotice())
        val newEvent = checkNotNull(store.get(newer)?.pendingTerminalNotice())
        val first = checkNotNull(store.claimTerminalNotice(newEvent, postingAllowed = true, queueFinishedEnabledAtMillis = 1L))
        assertFalse(first.queueFinishedAfterCommit)
        val second = checkNotNull(store.claimTerminalNotice(oldEvent, postingAllowed = false, queueFinishedEnabledAtMillis = 1L))
        assertFalse(second.alertAfterCommit)
        assertTrue(second.queueFinishedAfterCommit)
        assertNull(store.claimTerminalNotice(oldEvent, postingAllowed = true, queueFinishedEnabledAtMillis = 1L))
        assertNull(store.claimTerminalNotice(newEvent, postingAllowed = true, queueFinishedEnabledAtMillis = 1L))
    }

    @Test fun pausedOrWaitingWorkDoesNotFinishTheQueueAndNoHistoricalReplay() {
        val store = DownloadStore(app)
        val paused = seed("PAUSED")
        val complete = seed("SAVING")
        store.complete(complete, output)
        val event = checkNotNull(store.get(complete)?.pendingTerminalNotice())
        assertFalse(checkNotNull(store.claimTerminalNotice(event, true, queueFinishedEnabledAtMillis = 1L)).queueFinishedAfterCommit)
        store.mutate(paused) { it.put("state", "CANCELLED") }
        assertNull(store.claimTerminalNotice(event, true, queueFinishedEnabledAtMillis = 1L))
        assertNull(store.get(seed("COMPLETE"))?.pendingTerminalNotice())
    }

    @Test fun verifiedCompletionProofIsIndependentFromNoticePreferenceForDrainActions() {
        val store = DownloadStore(app)
        val id = seed("SAVING")
        store.complete(id, output)
        val claim = checkNotNull(store.claimTerminalNotice(checkNotNull(store.get(id)?.pendingTerminalNotice()),
            postingAllowed = false, queueFinishedEnabledAtMillis = 0L))
        assertTrue(claim.currentProcessSuccessAfterCommit)
        assertFalse(claim.queueFinishedAfterCommit)
        assertFalse(claim.alertAfterCommit)
    }

    @Test fun combinedQueueSnapshotTreatsPersistedWaitAndPauseAsOutstanding() {
        val store = DownloadStore(app)
        val id = seed("WAITING")
        assertTrue(store.hasOutstandingForCombinedQueueNotice())
        store.mutate(id) { it.put("state", "CANCELLED") }
        assertFalse(store.hasOutstandingForCombinedQueueNotice())
        val prefs = app.getSharedPreferences("reivex.torrents", 0)
        try {
            prefs.edit().putString("jobs", """[{"phase":"PAUSED"}]""").commit()
            assertTrue(com.reivex.browser.torrent.TorrentQueue.hasOutstandingForCombinedQueueNotice(app))
            prefs.edit().putString("jobs", """[{"phase":"READY","seedPending":true}]""").commit()
            assertFalse(com.reivex.browser.torrent.TorrentQueue.hasOutstandingForCombinedQueueNotice(app))
            prefs.edit().putString("jobs", """[null]""").commit()
            assertTrue(com.reivex.browser.torrent.TorrentQueue.hasOutstandingForCombinedQueueNotice(app))
        } finally {
            prefs.edit().remove("jobs").commit()
        }
    }

    @Test fun failureOrOptOutCannotAuthorizeQueueNotice() {
        val store = DownloadStore(app)
        val errored = seed("DOWNLOADING")
        val failure = store.commitTransferFailure(errored) { it.put("state", "ERROR") }
        assertFalse(checkNotNull(store.claimTerminalNotice(
            checkNotNull(failure.pendingTerminalNotice()), true, queueFinishedEnabledAtMillis = 1L,
        )).queueFinishedAfterCommit)
        val success = seed("SAVING")
        store.complete(success, output)
        assertFalse(checkNotNull(store.claimTerminalNotice(
            checkNotNull(store.get(success)?.pendingTerminalNotice()), true,
        )).queueFinishedAfterCommit)
    }

    @Test fun aCompletionThatPredatesTheQueueOptInStillPostsOnlyItsOwnCard() {
        val store = DownloadStore(app)
        val id = seed("SAVING")
        store.complete(id, output)
        val completed = checkNotNull(store.get(id))
        val event = checkNotNull(completed.pendingTerminalNotice())
        val claim = checkNotNull(store.claimTerminalNotice(
            event, postingAllowed = true,
            queueFinishedEnabledAtMillis = completed.json.getLong("completedAtEpochMillis") + 1,
        ))
        assertTrue(claim.alertAfterCommit)
        assertFalse(claim.queueFinishedAfterCommit)
    }

    @Test fun anUnconsumedSuccessFromAPriorProcessDoesNotAlertOrBlockTheLiveQueueSummary() {
        val store = DownloadStore(app)
        val historical = seed("SAVING")
        val current = seed("SAVING")
        val otherHistorical = seed("SAVING")
        for (id in listOf(historical, current, otherHistorical)) store.complete(id, output)
        // Simulate a replacement process, without fabricating a valid current process identifier.
        for (id in listOf(historical, otherHistorical)) store.mutate(id) { it.remove("queueSummaryProcessV1") }

        val historicalClaim = checkNotNull(store.claimTerminalNotice(
            checkNotNull(store.get(historical)?.pendingTerminalNotice()), true, queueFinishedEnabledAtMillis = 1L,
        ))
        assertTrue(historicalClaim.alertAfterCommit)
        assertFalse(historicalClaim.queueFinishedAfterCommit)
        val currentClaim = checkNotNull(store.claimTerminalNotice(
            checkNotNull(store.get(current)?.pendingTerminalNotice()), true, queueFinishedEnabledAtMillis = 1L,
        ))
        assertTrue(currentClaim.queueFinishedAfterCommit)
        val otherHistoricalClaim = checkNotNull(store.claimTerminalNotice(
            checkNotNull(store.get(otherHistorical)?.pendingTerminalNotice()), true, queueFinishedEnabledAtMillis = 1L,
        ))
        assertFalse(otherHistoricalClaim.queueFinishedAfterCommit)
    }

    @Test fun resultAndNotificationRevisionRollBackTogetherOnFailedWrite() {
        val id = seed("SAVING")
        val store = DownloadStore(app)
        ReiVexDownloadsDatabase(app).use { db ->
            db.transaction { connection ->
                connection.execSQL("""
                    CREATE TRIGGER fail_terminal_notice BEFORE UPDATE ON native_downloads
                    BEGIN SELECT RAISE(ABORT, 'test-only failure'); END
                """.trimIndent())
            }
        }
        assertThrows(SQLiteException::class.java) { store.complete(id, output) }
        val row = checkNotNull(DownloadStore(app).get(id))
        assertEquals("SAVING", row.state)
        assertNull(row.pendingTerminalNotice())
    }

    private fun seed(state: String): String {
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("state", state).put("name", "fixture.bin")
            .put("virtualUri", "").put("signature", "a".repeat(64)).put("generation", 7L)
        ReiVexDownloadsDatabase(app).use { db ->
            db.transaction { connection ->
                connection.insertOrThrow("native_downloads", null, ContentValues(3).apply {
                    put("id", id)
                    put("data", row.toString())
                    put("signature", row.optString("signature"))
                })
            }
        }
        return id
    }
}
