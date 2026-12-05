package com.reivex.browser.torrent

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class TorrentQueueIdentityTest {
    private val v1 = "magnet:?xt=urn:btih:" + "a".repeat(40)
    private val v2Topic = "urn:btmh:1220" + "b".repeat(64)
    private val hybrid = "$v1&xt=$v2Topic"

    @Test fun reservesAnIdentityBeforeSchedulingDuringConcurrentAdds() = runBlocking {
        val scheduled = Collections.synchronizedList(mutableListOf<String>())
        val queue = TorrentQueue(RuntimeEnvironment.getApplication()) { scheduled.add(it) }
        val start = CompletableDeferred<Unit>()
        val results = List(12) { i ->
            async(Dispatchers.Default) {
                start.await()
                runCatching { queue.enqueueMagnet(if (i % 2 == 0) hybrid else "$v1&dn=alternate") }
            }
        }
        start.complete(Unit)
        val attempts = results.awaitAll()

        assertEquals(1, attempts.count { it.isSuccess })
        assertTrue(attempts.filter { it.isFailure }.all { it.exceptionOrNull() is IOException })
        assertEquals(listOf(queue.jobs.value.single().id), scheduled.toList())
    }

    @Test fun keepsUnlinkedSingleHashMagnetsSeparateAcrossReload() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val queue = TorrentQueue(context) {}
        queue.enqueueMagnet(v1)
        queue.enqueueMagnet("magnet:?xt=$v2Topic")

        val reloaded = TorrentQueue(context) { error("Duplicate must never be scheduled") }
        assertEquals(2, reloaded.jobs.value.size)
        assertTrue(runCatching { reloaded.enqueueMagnet(hybrid) }.exceptionOrNull() is IOException)
        assertEquals(queue.jobs.value.map { it.id }, reloaded.jobs.value.map { it.id })
    }

    @Test fun magnetWithoutCachedMetadataCannotReceiveOverrideAndReviewDoesNotScheduleExtraWork() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("reivex.torrents", Context.MODE_PRIVATE)
        prefs.edit().remove("jobs").remove("tracker_overrides_v1").commit()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        try {
            queue.enqueueMagnet(v1)
            val job = queue.jobs.value.single()
            assertEquals(TorrentPrivacy.UNKNOWN, queue.trackerReview(job.id).privacy)
            val failure = runCatching {
                queue.addTrackerOverride(job.id, "https://tracker.example/announce")
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("A privacidade deste torrent ainda não pôde ser confirmada.", failure?.message)
            assertTrue(prefs.getString("tracker_overrides_v1", null).isNullOrBlank())
            assertEquals(listOf(job.id), scheduled)
        } finally {
            prefs.edit().remove("jobs").remove("tracker_overrides_v1").commit()
        }
    }

    @Test fun migratesLegacyNamesAndJobsWithoutRemovingPreviousDuplicates() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val root = File(context.noBackupFilesDir, "reivex-torrents")
        val ids = List(2) { UUID.randomUUID().toString() }
        val legacy = JSONArray()
        for (id in ids) {
            val directory = File(root, id).apply { mkdirs() }
            File(directory, "mode").writeText("magnet")
            File(directory, "source").writeText(hybrid)
            File(directory, "identity").writeText("btih:" + "a".repeat(40))
            File(directory, "data").writeText("staged bytes")
            legacy.put(JSONObject().put("id", id).put("title", "existing")
                .put("phase", "PAUSED").put("done", 12).put("total", 24))
        }
        context.getSharedPreferences("reivex.torrents", Context.MODE_PRIVATE)
            .edit().putString("jobs", legacy.toString()).commit()

        val queue = TorrentQueue(context) { error("Migration must never schedule work") }
        assertTrue(runCatching { queue.enqueueMagnet("magnet:?xt=$v2Topic") }.exceptionOrNull() is IOException)
        val reloaded = TorrentQueue(context) {}
        assertEquals(ids, reloaded.jobs.value.map { it.id })
        assertTrue(reloaded.jobs.value.all {
            it.phase == TorrentPhase.PAUSED && it.downloaded == 12L && it.total == 24L && it.identities.size == 2
        })
        for (id in ids) {
            assertEquals(hybrid, File(root, "$id/source").readText())
            assertEquals("staged bytes", File(root, "$id/data").readText())
        }
    }
}
