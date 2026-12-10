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

    @Test fun knownAndUnknownMobileHoldsSurviveRestartWithoutOpeningMissingSources() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val ids = (1..2).map { UUID.randomUUID().toString() }
        val bytes = 25L * 1024 * 1024
        val rows = JSONArray()
        ids.forEachIndexed { index, id ->
            val size = if (index == 0) bytes else -1L
            rows.put(JSONObject().put("id", id).put("phase", TorrentPhase.QUEUED.name)
                .put("total", bytes).put("done", 1024L)
                .put("mobilePayloadHoldV1", JSONObject().put("bytes", size)))
        }
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("jobs", rows.toString()).commit()
        com.reivex.browser.downloads.ReiVexPreferences(context).setPreference(
            com.reivex.browser.downloads.DOWNLOAD_MOBILE_FILE_LIMIT, "10",
        )
        val queue = TorrentQueue(context, isMobileSizeRestricted = { true })
        for (id in ids) {
            // No native staging exists: success here proves retry stops before looking for source data.
            assertTrue(queue.transfer(id) { error("A held torrent must not enter the downloader.") })
        }
        assertEquals(listOf(TorrentMobilePayloadHold(bytes), TorrentMobilePayloadHold(null)),
            queue.jobs.value.map { it.mobilePayloadHold })
        assertTrue(queue.jobs.value.all { it.phase == TorrentPhase.QUEUED && it.downloaded == 1024L })
    }

    @Test fun requiredTorrentProxyKeepsDownloadAndSeedStagingWithoutStartingNative() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val download = UUID.randomUUID().toString()
        val seed = UUID.randomUUID().toString()
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("options_v1", TorrentOptions(seeding = true).encode())
            .putString("jobs", JSONArray()
                .put(JSONObject().put("id", download).put("phase", TorrentPhase.QUEUED.name)
                    .put("total", 2048L).put("done", 1024L))
                .put(JSONObject().put("id", seed).put("phase", TorrentPhase.SAVED.name)
                    .put("total", 2048L).put("done", 2048L).put("seedPending", true)).toString()).commit()
        TorrentProxyScope(context).save(true)
        try {
            val queue = TorrentQueue(context)
            assertTrue(queue.transfer(download) { assertEquals(TORRENT_PROXY_BLOCKED, it.error) })
            assertTrue(queue.seed(seed) { error("Protected seeds must not enter native P2P.") })
            val jobs = TorrentQueue(context).jobs.value.associateBy(TorrentJob::id)
            assertEquals(TorrentPhase.QUEUED, jobs.getValue(download).phase)
            assertEquals(1024L, jobs.getValue(download).downloaded)
            assertEquals(TORRENT_PROXY_BLOCKED, jobs.getValue(download).error)
            assertTrue(jobs.getValue(seed).seedPending)
            assertEquals(TorrentPhase.SAVED, jobs.getValue(seed).phase)
            val result = runCatching {
                queue.inspectMagnet("magnet:?xt=urn:btih:0123456789012345678901234567890123456789")
            }.exceptionOrNull()
            assertTrue(result is TorrentMetadataPreflightFailure)
            assertEquals(TORRENT_PROXY_BLOCKED, result?.message)
        } finally {
            TorrentProxyScope(context).save(false)
        }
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

    @Test fun stagedTorrentAfterOneHundredMissingRowsIsStillAdmitted() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val ids = (1..120).map { UUID.randomUUID().toString() }
        val last = ids.last()
        val identity = checkNotNull(TorrentIdentity.parse("btih:" + "b".repeat(40)))
        val payload = ByteArray(24) { it.toByte() }
        val rows = JSONArray()
        for (id in ids) rows.put(JSONObject().put("id", id).put("phase", TorrentPhase.READY.name)
            .put("total", payload.size.toLong()).put("done", payload.size.toLong())
            .put("infoHashes", JSONArray().put(identity.storedValue())))
        context.getSharedPreferences("reivex.torrents", 0).edit()
            .putString("options_v1", TorrentOptions(seeding = true).encode())
            .putString("jobs", rows.toString()).commit()

        val folder = java.io.File(context.noBackupFilesDir, "reivex-torrents/$last").apply { mkdirs() }
        java.io.File(folder, "mode").writeText("file")
        java.io.File(folder, "source").writeBytes(byteArrayOf(1, 2, 3))
        val member = java.io.File(folder, "data/complete.bin").apply {
            checkNotNull(parentFile).mkdirs()
            writeBytes(payload)
        }
        try {
            val scheduled = mutableListOf<String>()
            val queue = TorrentQueue(context, scheduleSeedWork = { scheduled += it },
                inspectSeedDescriptor = { TorrentManifest("Torrent", listOf(TorrentMember("complete.bin",
                    payload.size.toLong(), index = 0)), setOf(identity), "fixture") })
            assertEquals(TorrentBatchSeedResult(1, 119), queue.seedReadyBatch(ids.toSet()))
            assertEquals(listOf(last), scheduled)
            assertEquals(listOf(last), queue.jobs.value.filter { it.seedPending }.map { it.id })
            assertTrue(member.readBytes().contentEquals(payload))
        } finally {
            folder.deleteRecursively()
        }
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
