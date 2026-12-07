package com.reivex.browser.torrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35])
class TorrentPreviewCacheQueueTest {
    @Test fun coldTrackerlessPreviewCannotStartOfflineButExactWarmPreviewNeedsNoDiscovery() = runBlocking {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val cache = VerifiedTorrentPreviewCache(inspectDescriptor = { TorrentNativeRunner.descriptorTrackerMetadata(it) })
        val queue = TorrentQueue(RuntimeEnvironment.getApplication(), verifiedTorrentPreviews = cache)
        queue.saveOptions(queue.readOptions().copy(dht = false))
        val output = ByteArrayOutputStream()
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val created = TorrentCreateMetainfo.create(payload.inputStream(), payload.size.toLong(), "sample.txt", output)
        val descriptor = output.toByteArray()
        val manifest = TorrentNativeRunner.descriptorManifest(descriptor).copy(verifiedV1PreviewDescriptor = descriptor)
        assertTrue(runCatching { queue.inspectMagnet(created.magnetUri) }.exceptionOrNull() is TorrentMetadataDiscoveryUnavailable)
        assertTrue(cache.remember(manifest.identities, manifest, anonymous = false))
        val warm = queue.inspectMagnet(created.magnetUri)
        assertEquals(manifest.identities, warm.identities)
        assertEquals(manifest.files, warm.files)
        assertEquals(0, warm.files.single().index)
        assertEquals(torrentMagnetRevision(warm.identities, warm.files), warm.descriptorRevision)
        val invalidated = queue.readOptions()
        queue.saveOptions(invalidated.copy(anonymous = true))
        queue.saveOptions(invalidated)
        assertTrue(runCatching { queue.inspectMagnet(created.magnetUri) }.exceptionOrNull() is TorrentMetadataDiscoveryUnavailable)
        Unit
    }
}
