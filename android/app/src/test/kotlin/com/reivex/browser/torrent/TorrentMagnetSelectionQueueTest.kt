package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class TorrentMagnetSelectionQueueTest {
    @Test fun persistsExactSelectionAndLeavesExistingAllFilesPathAvailable() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        val v1 = TorrentIdentity("btih", "a".repeat(40))
        val source = "magnet:?xt=urn:btih:${v1.hex}"
        val files = listOf(
            TorrentMember("local/first.txt", 4, index = 0),
            TorrentMember("local/second.txt", 9, index = 2, fileOffset = 16384),
        )
        val revision = torrentMagnetRevision(setOf(v1), files)
        val manifest = TorrentManifest("local", files, setOf(v1), revision)
        assertTrue(runCatching { queue.enqueueMagnet(source, setOf(2)) }.exceptionOrNull() is TorrentMagnetSelectionChanged)
        assertTrue(scheduled.isEmpty())
        val selected = queue.enqueueMagnet(source, setOf(2), manifest, setOf(2))
        val ordinary = queue.enqueueMagnet("magnet:?xt=urn:btih:" + "b".repeat(40))
        val reloaded = TorrentQueue(context, scheduleWork = {})
        val row = reloaded.jobs.value.single { it.id == selected }
        assertEquals(setOf(2), row.selectedFiles)
        assertEquals(setOf(2), row.highPriorityFiles)
        assertEquals(revision, row.magnetManifestRevision)
        val plain = reloaded.jobs.value.single { it.id == ordinary }
        assertNotNull(plain)
        assertNull(plain.selectedFiles)
        assertNull(plain.magnetManifestRevision)
        assertEquals(listOf(selected, ordinary), scheduled)
    }
    @Test fun addingPausedIsDurableAndNeverSchedulesOrRecoversItAsRunning() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        val magnet = "magnet:?xt=urn:btih:" + "c".repeat(40)
        val id = queue.enqueueMagnet(magnet, startImmediately = false, displayTitle = " Episódio 3 ")
        val restored = TorrentQueue(context, scheduleWork = { scheduled += it })
        restored.recoverPendingWork()
        assertTrue(scheduled.isEmpty())
        val row = restored.jobs.value.single { it.id == id }
        assertEquals(TorrentPhase.PAUSED, row.phase)
        assertEquals("Episódio 3", row.title)
        restored.resume(id)
        assertEquals(listOf(id), scheduled)
    }

}
