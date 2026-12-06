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
    @Test fun reviewedHandoffStaysPausedUntilExplicitResume() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        val identity = TorrentIdentity("btih", "c".repeat(40))
        val source = "magnet:?xt=urn:btih:${identity.hex}&dn=Não-usar-este-rótulo"
        val files = listOf(
            TorrentMember("local/first.txt", 4, index = 0),
            TorrentMember("local/second.txt", 9, index = 2, fileOffset = 16384),
        )
        val revision = torrentMagnetRevision(setOf(identity), files)
        val manifest = TorrentManifest("Torrent verificado", files, setOf(identity), revision)
        assertTrue(runCatching {
            queue.enqueueMagnet(source, setOf(2), manifest.copy(descriptorRevision = "alterada"),
                startImmediately = false)
        }.exceptionOrNull() is TorrentMagnetSelectionChanged)
        assertTrue(queue.jobs.value.isEmpty())

        val held = queue.enqueueMagnet(source, setOf(2), manifest, startImmediately = false)
        val restored = TorrentQueue(context, scheduleWork = { scheduled += it })
        val row = restored.jobs.value.single()
        assertEquals(held, row.id)
        assertEquals(TorrentPhase.PAUSED, row.phase)
        assertEquals("Torrent verificado", row.title)
        assertEquals(setOf(2), row.selectedFiles)
        assertEquals(revision, row.magnetManifestRevision)
        restored.recoverPendingWork()
        assertTrue(scheduled.isEmpty())
        restored.resume(held)
        assertEquals(listOf(held), scheduled)
        assertEquals(TorrentPhase.QUEUED, restored.jobs.value.single().phase)
    }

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
}
