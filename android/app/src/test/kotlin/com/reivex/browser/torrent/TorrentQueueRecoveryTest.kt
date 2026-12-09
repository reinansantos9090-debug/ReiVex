package com.reivex.browser.torrent

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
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
@Config(application = Application::class, sdk = [35])
class TorrentQueueRecoveryTest {
    private class SimulatedProcessDeath : Error()

    @Test fun durableQueuedTorrentIsRescheduledAfterProcessRestart() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val stopped = TorrentQueue(context, scheduleWork = {
            throw SimulatedProcessDeath()
        })
        try {
            stopped.enqueueMagnet("magnet:?xt=urn:btih:0123456789012345678901234567890123456789")
            throw AssertionError("The injected scheduler should stop this enqueue.")
        } catch (_: SimulatedProcessDeath) {
            // add() committed the queue item before the simulated process stop.
        }
        val job = stopped.jobs.value.single()
        assertEquals(TorrentPhase.QUEUED, job.phase)

        val scheduled = mutableListOf<String>()
        val restarted = TorrentQueue(context, scheduleWork = { id -> scheduled += id })
        restarted.recoverPendingWork()

        assertEquals(listOf(job.id), scheduled)
        assertEquals(TorrentPhase.QUEUED, restarted.jobs.value.single().phase)
    }

    @Test fun persistedSeedingIntentIsReenqueuedAfterProcessRestart() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("options_v1", TorrentOptions(seeding = true).encode())
            .putString("jobs", JSONArray().put(JSONObject()
                .put("id", id).put("title", "Torrent").put("phase", TorrentPhase.SAVED.name)
                .put("total", 100L).put("seedPending", true).put("seedBytes", 0L)
                .put("seedMillis", 0L)).toString())
            .commit()

        val scheduled = mutableListOf<String>()
        val restarted = TorrentQueue(context, scheduleSeedWork = { scheduled += it })
        restarted.recoverPendingWork()

        assertEquals(listOf(id), scheduled)
        assertTrue(restarted.jobs.value.single().seedPending)
    }

    @Test fun batchSeedDoesNotScheduleCompletedRowsWithoutLocalStaging() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val missing = UUID.randomUUID().toString()
        val exported = UUID.randomUUID().toString()
        val rows = JSONArray().put(JSONObject().put("id", missing).put("phase", TorrentPhase.READY.name)
            .put("total", 80L).put("done", 80L))
            .put(JSONObject().put("id", exported).put("phase", TorrentPhase.SAVED.name)
                .put("total", 80L).put("done", 80L))
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("options_v1", TorrentOptions(seeding = true).encode())
            .putString("jobs", rows.toString()).commit()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleSeedWork = { id -> scheduled += id })

        assertEquals(TorrentBatchSeedResult(0, 2), queue.seedReadyBatch(setOf(missing, exported)))
        assertTrue(scheduled.isEmpty())
        assertTrue(queue.jobs.value.none { it.seedPending })
        assertEquals(listOf(TorrentPhase.READY, TorrentPhase.SAVED), queue.jobs.value.map { it.phase })
    }

    @Test fun failedBatchSeedSchedulingRollsBackOnlyTheAdmission() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        val identity = checkNotNull(TorrentIdentity.parse("btih:" + "a".repeat(40)))
        val payload = ByteArray(80) { it.toByte() }
        val rows = JSONArray().put(JSONObject().put("id", id).put("phase", TorrentPhase.READY.name)
            .put("total", 80L).put("done", 80L).put("seedBytes", 12L).put("seedMillis", 900L)
            .put("infoHashes", JSONArray().put(identity.storedValue())))
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("options_v1", TorrentOptions(seeding = true).encode())
            .putString("jobs", rows.toString()).commit()
        val folder = java.io.File(context.noBackupFilesDir, "reivex-torrents/$id").apply { mkdirs() }
        java.io.File(folder, "mode").writeText("file")
        java.io.File(folder, "source").writeBytes(byteArrayOf(1, 2, 3))
        val member = java.io.File(folder, "data/complete.bin").apply {
            checkNotNull(parentFile).mkdirs()
            writeBytes(payload)
        }
        try {
            val queue = TorrentQueue(context, scheduleSeedWork = { throw java.io.IOException("scheduler unavailable") },
                inspectSeedDescriptor = { TorrentManifest("Torrent", listOf(TorrentMember("complete.bin", 80L, index = 0)),
                    setOf(identity), "fixture") })
            assertEquals(TorrentBatchSeedResult(0, 1), queue.seedReadyBatch(setOf(id)))
            val job = queue.jobs.value.single()
            assertFalse(job.seedPending)
            assertEquals(TorrentPhase.READY, job.phase)
            assertEquals("Não foi possível agendar a semeadura.", job.error)
            assertEquals(12L, job.seedBytes)
            assertEquals(900L, job.seedMillis)
            assertTrue(member.readBytes().contentEquals(payload))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun recoveryDoesNotStartQueuedTorrentsWhenDownloadsAreDisabled() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val stopped = TorrentQueue(context, scheduleWork = { throw SimulatedProcessDeath() })
        try {
            stopped.enqueueMagnet("magnet:?xt=urn:btih:0123456789012345678901234567890123456789")
        } catch (_: SimulatedProcessDeath) {
            // Retain the durable queued item for the recovery step.
        }
        stopped.saveOptions(stopped.readOptions().copy(downloading = false))

        val scheduled = mutableListOf<String>()
        val restarted = TorrentQueue(context, scheduleWork = { id -> scheduled += id })
        restarted.recoverPendingWork()

        assertFalse(restarted.readOptions().mayDownload)
        assertEquals(emptyList<String>(), scheduled)
        assertEquals(TorrentPhase.QUEUED, restarted.jobs.value.single().phase)
    }

    @Test fun resumeDoesNotLoseWorkWhilePauseCancellationIsPending() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val hasWork = AtomicBoolean(false)
        val cancelStarted = CompletableDeferred<Unit>()
        val finishCancel = CompletableDeferred<Unit>()
        val scheduleWhilePending = CompletableDeferred<Unit>()
        val queue = TorrentQueue(context, scheduleWork = {
            if (cancelStarted.isCompleted && !finishCancel.isCompleted) scheduleWhilePending.complete(Unit)
            hasWork.compareAndSet(false, true)
        }, cancelDownloadWork = {
            cancelStarted.complete(Unit)
            finishCancel.await()
            hasWork.set(false)
        })
        val id = queue.enqueueMagnet("magnet:?xt=urn:btih:0123456789012345678901234567890123456789")
        val pause = async { queue.pause(id) }
        val premature = try {
            withTimeout(5_000) { cancelStarted.await() }
            val resume = async { queue.resume(id) }
            val early = withTimeoutOrNull(750) { scheduleWhilePending.await(); true } ?: false
            finishCancel.complete(Unit)
            pause.await()
            resume.await()
            early
        } finally {
            finishCancel.complete(Unit)
        }
        assertFalse(premature)
        assertEquals(TorrentPhase.QUEUED, queue.jobs.value.single().phase)
        assertTrue(hasWork.get())
    }

    @Test fun incompleteHistoryRowDoesNotEraseValidQueuedTorrents() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val ids = List(2) { UUID.randomUUID().toString() }
        val prefs = context.getSharedPreferences("reivex.torrents", 0)
        fun row(id: String) = JSONObject().put("id", id).put("title", "Torrent").put("phase", "QUEUED")
        assertTrue(prefs.edit().putString("jobs", JSONArray().put(row(ids[0]))
            .put(JSONObject().put("phase", "QUEUED")).put(row(ids[1])).toString()).commit())
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        queue.recoverPendingWork()
        assertEquals(ids, queue.jobs.value.map { it.id })
        assertEquals(ids, scheduled)
    }
}
