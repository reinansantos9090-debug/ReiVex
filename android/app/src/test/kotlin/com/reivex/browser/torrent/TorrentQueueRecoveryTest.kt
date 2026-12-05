package com.reivex.browser.torrent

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
}
