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


    @Test fun retainsOnlyVerifiedMatchingV1PreviewMetadataBeforeScheduling() = runBlocking {
        org.junit.Assume.assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val context = RuntimeEnvironment.getApplication()
        fun descriptor(name: String): Pair<TorrentCreateMetainfo.Created, ByteArray> {
            val bytes = java.io.ByteArrayOutputStream()
            val payload = byteArrayOf(42, 5, 8, 2)
            val created = TorrentCreateMetainfo.create(payload.inputStream(), payload.size.toLong(), name, bytes)
            return created to bytes.toByteArray()
        }
        val (validTorrent, validBytes) = descriptor("verified.bin")
        val (differentTorrent, differentBytes) = descriptor("different.bin")
        fun preview(bytes: ByteArray, storedResult: ByteArray): TorrentManifest {
            val parsed = TorrentNativeRunner.descriptorManifest(bytes)
            return parsed.copy(descriptorRevision = torrentMagnetRevision(parsed.identities, parsed.files),
                verifiedV1PreviewDescriptor = storedResult)
        }
        val scheduled = mutableListOf<String>()
        val queue = TorrentQueue(context, scheduleWork = { scheduled += it })
        val sourceTracker = "https://tracker.example/announce"
        val validMagnet = validTorrent.magnetUri + "&tr=https%3A%2F%2Ftracker.example%2Fannounce"
        val (validId, badId) = listOf(
            queue.enqueueMagnet(validMagnet, setOf(0), preview(validBytes, validBytes),
                startImmediately = false),
            queue.enqueueMagnet(differentTorrent.magnetUri, setOf(0), preview(differentBytes, validBytes),
                startImmediately = false),
        )
        val verified = java.io.File(queue.progressiveStagingDirectory(validId), "metadata")
        val mismatched = java.io.File(queue.progressiveStagingDirectory(badId), "metadata")
        assertTrue(verified.readBytes().contentEquals(validBytes))
        assertTrue(!mismatched.exists())
        val trackerReview = queue.trackerReview(validId)
        assertEquals(TorrentPrivacy.PUBLIC, trackerReview.privacy)
        assertEquals(listOf(sourceTracker), trackerReview.rows.map { it.url })
        assertTrue(runCatching { queue.addTrackerOverride(validId, sourceTracker) }.isFailure)
        assertTrue(queue.jobs.value.all { it.selectedFiles == setOf(0) && it.phase == TorrentPhase.PAUSED })
        assertTrue(scheduled.isEmpty())
    }

}
