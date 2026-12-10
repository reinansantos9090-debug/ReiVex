package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadQueueGroupsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val codec = object : DownloadSecretCodec {
        override fun encrypt(text: String) = text
        override fun decrypt(text: String) = text
    }

    private fun seed(state: String = "QUEUED", retryAt: Long = 0L, createdAt: Long? = null): String {
        val id = UUID.randomUUID().toString()
        val row = JSONObject().put("id", id).put("name", "arquivo").put("state", state)
            .put("bytes", 211L).put("nextAttempt", retryAt)
        createdAt?.let { row.put("created", it) }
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

    @Test fun expandedQueueCapacityKeepsExistingIdsAndObservesWritesAcrossStores() {
        val first = DownloadQueueGroups(app)
        val second = DownloadQueueGroups(app)
        val existing = first.create("Original", held = true)
        assertTrue(second.all().single { it.id == existing.id }.held)
        repeat(98) { first.create("Fila ${it + 1}") }
        assertEquals(100, second.all().size)
        assertThrows(IllegalArgumentException::class.java) { first.create("Excedente") }
        second.setHeld(existing.id, false)
        assertEquals("Original", first.all().single { it.id == existing.id }.name)
        assertFalse(first.all().single { it.id == existing.id }.held)
    }

    @Test fun batchMovePreservesManualPauseAndRetryAndCannotPartiallyMoveWhenOneStarts() {
        val store = DownloadStore(app)
        val paused = seed("PAUSED", retryAt = 700L)
        val waiting = seed("WAITING", retryAt = 900L)
        val started = seed()
        val destination = store.createDownloadQueue("Destinos", held = true)
        store.claimPending(started, 100L)
        assertThrows(IllegalArgumentException::class.java) {
            store.assignDownloadQueues(linkedSetOf(paused, waiting, started), destination.id)
        }
        assertEquals(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, store.get(paused)?.queueGroupId)
        assertEquals(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, store.get(waiting)?.queueGroupId)
        assertEquals(2, store.assignDownloadQueues(setOf(paused, waiting), destination.id))
        assertEquals(0, store.assignDownloadQueues(setOf(paused, waiting), destination.id))
        assertEquals("PAUSED", store.get(paused)?.state)
        assertEquals("WAITING", store.get(waiting)?.state)
        assertEquals(700L, store.get(paused)?.json?.optLong("nextAttempt"))
        assertEquals(900L, store.get(waiting)?.json?.optLong("nextAttempt"))
        assertEquals(211L, store.get(paused)?.bytes)
        assertNull(store.claimPending(waiting, Long.MAX_VALUE))
    }

    @Test fun queueLimitAndPriorityPersistAndStaleAdmissionsCannotBypassUpdatedSettings() {
        val store = DownloadStore(app)
        val high = store.createDownloadQueue("Prioridade")
        val low = store.createDownloadQueue("Regular")
        val held = store.createDownloadQueue("Retida", held = true)
        // Admission breaks equal-priority ties by creation time, then ID.
        // Give the older task an explicit timestamp instead of relying on random UUID order.
        val high1 = seed(createdAt = 1L)
        val high2 = seed(createdAt = 2L)
        val low1 = seed(createdAt = 3L)
        val held1 = seed(createdAt = 4L)
        store.assignDownloadQueue(high1, high.id)
        store.assignDownloadQueue(high2, high.id)
        store.assignDownloadQueue(low1, low.id)
        store.assignDownloadQueue(held1, held.id)
        store.setDownloadQueueScheduling(high.id, 1, highPriority = true, rateKiB = 1024)

        val refreshed = DownloadStore(app)
        val groups = refreshed.downloadQueues()
        assertEquals(1, groups.single { it.id == high.id }.parallelLimit)
        assertTrue(groups.single { it.id == high.id }.highPriority)
        assertEquals(1024, groups.single { it.id == high.id }.rateKiB)
        val candidates = chooseDownloadQueueAdmissions(
            listOf(low1, held1, high1, high2).map { checkNotNull(refreshed.get(it)) },
            groups, emptyMap(), 2, 10L,
        )
        assertEquals(listOf(high1, low1), candidates.map { it.id })
        assertEquals("DOWNLOADING", refreshed.claimPending(high1, 10L, candidates.first())?.state)
        assertNull(refreshed.claimPending(high2, 10L, DownloadQueueAdmission(high2, high.id, activeBefore = 1)))
        refreshed.assignDownloadQueue(low1, high.id)
        assertNull(refreshed.claimPending(low1, 10L, candidates.last()))
        val whileActive = chooseDownloadQueueAdmissions(
            listOf(high1, high2, low1, held1).map { checkNotNull(refreshed.get(it)) },
            groups, mapOf(high1 to high.id), 3, 12L,
        )
        assertTrue(whileActive.isEmpty())
        assertEquals("QUEUED", refreshed.get(high2)?.state)
    }

    @Test fun equalCreationTimesUseStableIdOrderRegardlessOfInputOrder() {
        val store = DownloadStore(app)
        val ids = List(3) { seed(createdAt = 1L) }.sorted()
        val jobs = ids.reversed().map { checkNotNull(store.get(it)) }
        val groups = store.downloadQueues()
        val expected = ids.take(2)
        assertEquals(expected, chooseDownloadQueueAdmissions(jobs, groups, emptyMap(), 2, 10L).map { it.id })
        assertEquals(expected, chooseDownloadQueueAdmissions(jobs.reversed(), groups, emptyMap(), 2, 10L).map { it.id })
    }

    @Test fun admitsAndClaimsFiveButLeavesSixthQueued() {
        val store = DownloadStore(app)
        val group = store.createDownloadQueue("Transferências")
        val ids = List(6) { seed() }
        ids.forEach { store.assignDownloadQueue(it, group.id) }
        store.setDownloadQueueScheduling(group.id, 5, highPriority = false)
        assertThrows(IllegalArgumentException::class.java) {
            store.setDownloadQueueScheduling(group.id, 6, highPriority = false)
        }

        val reopened = DownloadStore(app)
        val groups = reopened.downloadQueues()
        val all = reopened.all()
        assertEquals(5, groups.single { it.id == group.id }.parallelLimit)
        assertEquals(2, chooseDownloadQueueAdmissions(all, groups, emptyMap(), 2, 10L).size)
        val planned = chooseDownloadQueueAdmissions(all, groups, emptyMap(), MAX_QUEUE_SIMULTANEOUS, 10L)
        assertEquals(listOf(0, 1, 2, 3, 4), planned.map { it.activeBefore })
        for (admission in planned) {
            assertEquals("DOWNLOADING", reopened.claimPending(admission.id, 10L, admission)?.state)
        }

        val active = planned.associate { it.id to it.groupId }
        val remaining = ids.single { it !in active }
        assertTrue(chooseDownloadQueueAdmissions(reopened.all(), groups, active, MAX_QUEUE_SIMULTANEOUS, 10L).isEmpty())
        assertNull(reopened.claimPending(remaining, 10L, DownloadQueueAdmission(remaining, group.id, activeBefore = 5)))
        assertEquals("QUEUED", reopened.get(remaining)?.state)
    }

    @Test fun forceIsOneEligibleAdmissionNotAnOverrideOfRetryOrHold() {
        val store = DownloadStore(app)
        val ordinary = seed()
        val maximum = seed()
        val forced = seed("WAITING", retryAt = 900L)
        val held = seed()
        val heldGroup = store.createDownloadQueue("Retida", held = true)
        store.assignDownloadQueue(held, heldGroup.id)
        store.setQueuePriority(ordinary, DownloadQueuePriority.LOW)
        store.setQueuePriority(maximum, DownloadQueuePriority.MAXIMUM)
        store.preferNextEligibleDownload(forced)
        store.preferNextEligibleDownload(held)
        fun order(now: Long) =
            chooseDownloadQueueAdmissions(store.all(), store.downloadQueues(), emptyMap(), 5, now).map { it.id }

        assertEquals(listOf(maximum, ordinary), order(899L))
        assertEquals(listOf(forced, maximum, ordinary), order(900L))
        assertNull(store.claimPending(held, 900L))
        assertEquals("DOWNLOADING", store.claimPending(forced, 900L)?.state)
        assertFalse(checkNotNull(store.get(forced)).json.optBoolean(DOWNLOAD_PREFER_NEXT))
        assertThrows(IllegalArgumentException::class.java) { store.preferNextEligibleDownload(forced) }
    }

    @Test fun topPlacementReordersNewTasksOnlyWithinTheirPriority() {
        val store = DownloadStore(app)
        val standard = seed()
        val top = seed()
        val priority = seed()
        store.mutate(standard) { it.put("created", 100L) }
        store.mutate(top) { it.put("created", 200L)
            .put(DOWNLOAD_QUEUE_ADDED_AT, downloadQueuePlacementAt(200L, "TOP")) }
        store.setQueuePriority(priority, DownloadQueuePriority.HIGH)

        val ordered = chooseDownloadQueueAdmissions(store.all(), store.downloadQueues(), emptyMap(), 5, 200L)
        assertEquals(listOf(priority, top, standard), ordered.map { it.id })
    }

    @Test fun weeklyWindowPersistsAndBlocksOnlyNewClaims() {
        fun monday(hour: Int): Long = java.util.Calendar.getInstance().apply {
            clear()
            set(2026, java.util.Calendar.DECEMBER, 7, hour, 0)
        }.timeInMillis
        val before = monday(7)
        val inside = monday(9)
        val after = monday(13)
        val store = DownloadStore(app)
        val group = store.createDownloadQueue("Agendados")
        val window = DownloadQueueWindow(1, 480, 720)
        val first = seed()
        val second = seed()
        store.assignDownloadQueue(first, group.id)
        store.assignDownloadQueue(second, group.id)
        store.setDownloadQueueWindow(group.id, window)
        val refreshed = DownloadStore(app)
        assertEquals(window, refreshed.downloadQueues().single { it.id == group.id }.window)
        assertNull(refreshed.claimPending(first, before))
        assertEquals("DOWNLOADING", refreshed.claimPending(first, inside)?.state)
        assertNull(refreshed.claimPending(second, inside, liveClock = { after }))
        assertNull(refreshed.claimPending(second, after))
        assertEquals("DOWNLOADING", refreshed.get(first)?.state)
        refreshed.setDownloadQueueWindow(group.id, null)
        assertEquals("DOWNLOADING", refreshed.claimPending(second, after)?.state)
    }

    @Test fun oldRowsUseDefaultAndItsHoldPersistsForNewStore() {
        val store = DownloadStore(app)
        val oldId = seed()
        assertEquals(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, store.get(oldId)?.queueGroupId)
        store.setDownloadQueueHeld(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, true)
        val reopened = DownloadStore(app)
        assertTrue(reopened.downloadQueues().single().held)
        assertNull(reopened.claimPending(oldId, 100L))
        reopened.setDownloadQueueHeld(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, false)
        assertEquals("DOWNLOADING", reopened.claimPending(oldId, 100L)?.state)
    }

    @Test fun namedGroupsBlockOnlyTheirOwnStartsAndRetainDeadlinesAndManualPauses() {
        val store = DownloadStore(app)
        val waiting = seed("WAITING", retryAt = 100L)
        val manuallyPaused = seed("PAUSED")
        val regular = seed()
        val team = store.createDownloadQueue("Trabalho")
        store.assignDownloadQueue(waiting, team.id)
        store.assignDownloadQueue(manuallyPaused, team.id)
        store.renameDownloadQueue(team.id, "Pessoal")
        store.setDownloadQueueHeld(team.id, true)

        val reopened = DownloadStore(app)
        assertEquals("Pessoal", reopened.downloadQueues().first { it.id == team.id }.name)
        assertTrue(team.id in reopened.heldDownloadQueueIds())
        assertNull(reopened.claimPending(waiting, 150L))
        assertEquals("DOWNLOADING", reopened.claimPending(regular, 150L)?.state)
        reopened.setDownloadQueueHeld(team.id, false)
        assertFalse(team.id in reopened.heldDownloadQueueIds())
        assertEquals("PAUSED", reopened.get(manuallyPaused)?.state)
        assertNull(reopened.claimPending(manuallyPaused, 150L))
        assertEquals(100L, reopened.get(waiting)?.json?.optLong("nextAttempt"))
        assertNull(reopened.claimPending(waiting, 99L))
        assertEquals("DOWNLOADING", reopened.claimPending(waiting, 100L)?.state)
    }

    @Test fun deletingMovesExistingMembersWithoutRemovingOrRestartingThem() {
        val store = DownloadStore(app)
        val id = seed("PAUSED", retryAt = 100L)
        val queue = store.createDownloadQueue("Filmes")
        store.assignDownloadQueue(id, queue.id)
        store.setDownloadQueueHeld(queue.id, true)
        store.deleteDownloadQueue(queue.id)

        val moved = checkNotNull(store.get(id))
        assertEquals(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, moved.queueGroupId)
        assertEquals("PAUSED", moved.state)
        assertEquals(211L, moved.bytes)
        assertEquals(100L, moved.json.optLong("nextAttempt"))
        assertThrows(IllegalArgumentException::class.java) { store.assignDownloadQueue(id, queue.id) }
        assertThrows(IllegalArgumentException::class.java) {
            store.deleteDownloadQueue(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID)
        }
    }

    @Test fun packageEnqueueIsAssignedBeforeHeldQueueCanClaimIt() = runBlocking {
        val store = DownloadStore(app, codec)
        val group = store.createDownloadQueue("Pacote", held = true)
        val item = store.enqueue(
            url = "https://cdn.example.test/video.mp4", name = "video.mp4", destination = "",
            expectedHash = "", hashType = "SHA-256", headers = emptyMap(),
            initialQueueGroupId = group.id,
        )

        assertEquals(group.id, item.queueGroupId)
        assertTrue(store.downloadQueues().single { it.id == group.id }.held)
        assertNull(store.claimPending(item.id, System.currentTimeMillis()))
        store.removeEmptyHeldDownloadQueue(group.id)
        assertEquals(group.id, store.get(item.id)?.queueGroupId)
        assertTrue(store.downloadQueues().single { it.id == group.id }.held)
    }

    @Test fun packageRegistrationPreventsConcurrentReleaseUntilRowsAreRegistered() {
        val groups = DownloadQueueGroups(app)
        val queueScreen = DownloadQueueGroups(app)
        val queue = groups.create("Pacote concorrente", held = true, registeringPackage = true)

        assertThrows(IllegalStateException::class.java) { queueScreen.setHeld(queue.id, false) }
        assertTrue(groups.all().single { it.id == queue.id }.held)
        assertThrows(IllegalStateException::class.java) {
            queueScreen.delete(queue.id) { error("Não pode mover membros durante o registro") }
        }

        assertTrue(groups.finishPackageRegistration(queue.id, release = true))
        assertFalse(groups.all().single { it.id == queue.id }.held)
    }

    @Test fun registrationBlocksMovingMembersUntilPackageIsFinished() = runBlocking {
        val store = DownloadStore(app, codec)
        val group = store.createRegisteringPackageQueue("Pacote")
        val item = store.enqueue(
            "https://example.test/video.mp4", "video.mp4", "", "", "SHA-256", emptyMap(),
            initialQueueGroupId = group.id,
        )
        assertThrows(IllegalStateException::class.java) {
            store.assignDownloadQueue(item.id, DEFAULT_DOWNLOAD_QUEUE_GROUP_ID)
        }
        assertNull(store.claimPending(item.id, Long.MAX_VALUE))
        assertFalse(store.finishPackageQueueRegistration(group.id, release = false))
        assertTrue(store.downloadQueues().single { it.id == group.id }.held)
        assertNull(store.claimPending(item.id, Long.MAX_VALUE))
        store.setDownloadQueueHeld(group.id, false)
        assertEquals("DOWNLOADING", store.claimPending(item.id, Long.MAX_VALUE)?.state)
    }

    @Test fun packageDuplicatePreservesOriginalAndEmptyCleanupOnlyRemovesItsOwnGroup() = runBlocking {
        val store = DownloadStore(app, codec)
        val url = "https://cdn.example.test/video.mp4"
        val original = store.enqueue(url, "original.mp4", "", "", "SHA-256", emptyMap(), initialPaused = true)
        val other = store.createDownloadQueue("Outra fila", held = true)
        val group = store.createDownloadQueue("Pacote", held = true)

        val duplicate = runCatching {
            store.enqueue(url, "replacement.mp4", "", "", "SHA-256", emptyMap(), initialQueueGroupId = group.id)
        }
        assertTrue(duplicate.exceptionOrNull() is DownloadPackageDuplicateException)
        store.removeEmptyHeldDownloadQueue(group.id)
        assertEquals(setOf(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, other.id), store.downloadQueues().map { it.id }.toSet())
        assertEquals(original.json.toString(), store.all().single().json.toString())
    }

    @Test fun rejectedInsertLeavesNoRowsAndEmptyHeldGroupCanBeRemoved() = runBlocking {
        val store = DownloadStore(app, codec)
        val group = store.createDownloadQueue("Pacote", held = true)
        val rejected = runCatching {
            store.enqueue(
                "https://cdn.example.test/video.mp4", "video.mp4", "", "", "SHA-256", emptyMap(),
                initialQueueGroupId = group.id, beforePackageInsert = { error("Document changed") },
            )
        }

        assertEquals("Document changed", rejected.exceptionOrNull()?.message)
        assertTrue(store.all().isEmpty())
        store.removeEmptyHeldDownloadQueue(group.id)
        assertEquals(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, store.downloadQueues().single().id)
    }

    @Test fun heldQueueLetsClaimedTransferFinishWithoutReassigningIt() {
        val store = DownloadStore(app)
        val id = seed()
        val queue = store.createDownloadQueue("Em andamento")
        store.assignDownloadQueue(id, queue.id)
        assertEquals("DOWNLOADING", store.claimPending(id, 0L)?.state)
        store.setDownloadQueueHeld(queue.id, true)
        assertEquals("DOWNLOADING", store.get(id)?.state)
        assertThrows(IllegalStateException::class.java) {
            store.assignDownloadQueue(id, DEFAULT_DOWNLOAD_QUEUE_GROUP_ID)
        }
        assertEquals(queue.id, store.get(id)?.queueGroupId)
    }
}
