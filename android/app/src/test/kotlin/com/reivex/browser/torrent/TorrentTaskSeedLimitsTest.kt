package com.reivex.browser.torrent

import android.app.Application
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TorrentTaskSeedLimitsTest {
    @Test fun usesTheLowerCeilingsWithoutRelaxingGlobalSlotsRateOrDisable() {
        val global = TorrentOptions(seeding = true, seedRatioPercent = 125, seedMinutes = 50,
            simultaneousSeeds = 6, seedUploadKiB = 24)
        val limited = TorrentTaskSeedLimits(ratioPercent = 100, minutes = 80).effective(global)
        assertEquals(global.copy(seedRatioPercent = 100), limited)
        assertTrue(limited.allowsSeeding(uploaded = 99, seconds = 2_999, verifiedBytes = 100))
        assertFalse(limited.allowsSeeding(uploaded = 100, seconds = 2_999, verifiedBytes = 100))
        assertFalse(limited.allowsSeeding(uploaded = 99, seconds = 3_000, verifiedBytes = 100))
        assertFalse(limited.copy(seeding = false).allowsSeeding(0, 0, 100))
        assertFalse(limited.copy(enabled = false).allowsSeeding(0, 0, 100))
        val individualOnly = TorrentTaskSeedLimits(50, 1).effective(global.copy(seedRatioPercent = 0, seedMinutes = 0))
        assertEquals(50, individualOnly.seedRatioPercent)
        assertFalse(individualOnly.allowsSeeding(0, 60, 100))
    }

    @Test fun blankAndMalformedFieldsInheritWithoutOptingIntoAnything() {
        val defaults = TorrentTaskSeedLimits()
        assertEquals(defaults, TorrentTaskSeedLimits.fromFields("  ", ""))
        assertNull(defaults.encode())
        assertEquals(defaults, TorrentTaskSeedLimits.decode(null))
        assertEquals(defaults, TorrentTaskSeedLimits.decode(JSONObject().put("ratio", "12").put("minutes", 1.5)))
        assertEquals(defaults, TorrentTaskSeedLimits.decode(JSONObject().put("ratio", -1).put("minutes", Long.MAX_VALUE)))
        assertEquals(TorrentTaskSeedLimits(40, null),
            TorrentTaskSeedLimits.decode(JSONObject().put("ratio", 40).put("minutes", false)))
        assertEquals(TorrentTaskSeedLimits(10_000, 10_080), TorrentTaskSeedLimits.fromFields("10000", "10080"))
        assertNull(TorrentTaskSeedLimits.fromFields("0", "40"))
        assertNull(TorrentTaskSeedLimits.fromFields("30", "10081"))
    }

    @Test fun oldRowsInheritAndUserEditsSurviveQueueRecreationWithoutScheduling() = runBlocking {
        val active = newId()
        val other = newId()
        val scheduled = mutableListOf<String>()
        val queue = queue(
            TorrentOptions(seeding = true),
            seedRow(active, pending = false), seedRow(other, pending = false),
            onSchedule = { scheduled += it },
        )
        assertEquals(TorrentTaskSeedLimits(), queue.jobs.value.first { it.id == active }.taskSeedLimits)
        val limits = TorrentTaskSeedLimits(65, 3)
        queue.setTaskSeedLimits(active, limits)
        val fresh = restarted { scheduled += it }
        assertEquals(limits, fresh.jobs.value.first { it.id == active }.taskSeedLimits)
        assertEquals(TorrentTaskSeedLimits(), fresh.jobs.value.first { it.id == other }.taskSeedLimits)
        fresh.recoverPendingWork()
        assertFalse(fresh.jobs.value.first { it.id == active }.seedPending)
        assertTrue(scheduled.isEmpty())
        fresh.setTaskSeedLimits(active, TorrentTaskSeedLimits())
        assertEquals(TorrentTaskSeedLimits(), restarted().jobs.value.first { it.id == active }.taskSeedLimits)
    }

    @Test fun recoveryReschedulesOnlyWhenBothGlobalAndTaskLimitsStillAllow() = runBlocking {
        val time = newId()
        val ratio = newId()
        val allowed = newId()
        val scheduled = mutableListOf<String>()
        val queue = queue(
            TorrentOptions(seeding = true, seedRatioPercent = 90, seedMinutes = 5),
            seedRow(time, millis = 60_000, limits = TorrentTaskSeedLimits(minutes = 1)),
            seedRow(ratio, bytes = 70, limits = TorrentTaskSeedLimits(ratioPercent = 70)),
            seedRow(allowed, bytes = 69, millis = 59_000, limits = TorrentTaskSeedLimits(70, 1)),
            onSchedule = { scheduled += it },
        )
        queue.recoverPendingWork()
        assertEquals(listOf(allowed), scheduled)
        assertFalse(queue.jobs.value.first { it.id == time }.seedPending)
        assertFalse(queue.jobs.value.first { it.id == ratio }.seedPending)
        assertTrue(queue.jobs.value.first { it.id == allowed }.seedPending)
    }

    @Test fun nextRefreshUsesLatestCapNotWorkerSnapshotAndKeepsOtherEdits() = runBlocking {
        val active = newId()
        val other = newId()
        val scheduled = mutableListOf<String>()
        val queue = queue(
            TorrentOptions(seeding = true, seedRatioPercent = 200),
            seedRow(active, bytes = 45), seedRow(other),
            onSchedule = { scheduled += it },
        )
        val initial = queue.jobs.value.first { it.id == active }
        assertTrue(queue.applySeedProgress(initial, TorrentSeedProgress(4, 1_000, 1)).eligible)
        val newCap = TorrentTaskSeedLimits(50, 2)
        queue.setTaskSeedLimits(active, newCap)
        val otherCap = TorrentTaskSeedLimits(minutes = 3)
        queue.setTaskSeedLimits(other, otherCap)
        val exhausted = queue.applySeedProgress(initial, TorrentSeedProgress(5, 2_000, 1))
        assertFalse(exhausted.eligible)
        assertNull(exhausted.uploadLimit)
        assertFalse(exhausted.waitingForSlot)
        val reread = restarted().jobs.value
        assertEquals(50L, reread.first { it.id == active }.seedBytes)
        assertEquals(newCap, reread.first { it.id == active }.taskSeedLimits)
        assertEquals(otherCap, reread.first { it.id == other }.taskSeedLimits)
        assertTrue(scheduled.isEmpty())
    }

    @Test fun exhaustedTickClaimsStopBeforeItReleasesTheRowToTheEditor() = runBlocking {
        val id = newId()
        val cap = TorrentTaskSeedLimits(ratioPercent = 50)
        val scheduled = mutableListOf<String>()
        val queue = queue(
            TorrentOptions(seeding = true, seedRatioPercent = 200),
            seedRow(id, bytes = 45, limits = cap),
            onSchedule = { scheduled += it },
        )
        val initial = queue.jobs.value.single()
        assertFalse(queue.applySeedProgress(initial, TorrentSeedProgress(5, 1_000, 1)).eligible)
        val finishing = queue.jobs.value.single()
        assertTrue(finishing.seedFinishing)
        assertTrue(finishing.seedPending) // The old session may still own the private staging files.
        assertFalse(finishing.canEditSeedLimits)
        assertTrue(runCatching { queue.setTaskSeedLimits(id, TorrentTaskSeedLimits()) }
            .exceptionOrNull() is java.io.IOException)
        assertEquals(cap, queue.jobs.value.single().taskSeedLimits)
        val fresh = restarted { scheduled += it }
        assertFalse(fresh.jobs.value.single().seedFinishing)
        assertTrue(fresh.jobs.value.single().seedPending)
        fresh.recoverPendingWork()
        assertFalse(fresh.jobs.value.single().seedPending)
        assertTrue(scheduled.isEmpty())
    }

    private fun newId(): String = UUID.randomUUID().toString()

    private fun seedRow(
        id: String, bytes: Long = 0, millis: Long = 0, pending: Boolean = true,
        limits: TorrentTaskSeedLimits = TorrentTaskSeedLimits(),
    ): JSONObject = JSONObject().put("id", id).put("title", "Local fixture").put("phase", TorrentPhase.READY.name)
        .put("total", 100L).put("done", 100L).put("seedPending", pending).put("seedBytes", bytes)
        .put("seedMillis", millis).put("taskSeedLimits", limits.encode())

    private fun queue(
        global: TorrentOptions, vararg rows: JSONObject, onSchedule: suspend (String) -> Unit = {},
    ): TorrentQueue {
        RuntimeEnvironment.getApplication().getSharedPreferences("reivex.torrents", 0).edit().clear()
            .putString("options_v1", global.encode()).putString("jobs", JSONArray(rows.toList()).toString()).commit()
        return restarted(onSchedule)
    }

    private fun restarted(onSchedule: suspend (String) -> Unit = {}): TorrentQueue =
        TorrentQueue(RuntimeEnvironment.getApplication(), scheduleSeedWork = onSchedule)
}
