package com.reivex.browser.integration

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.reivex.browser.downloads.ProfileBoundMediaDataSource
import com.reivex.browser.downloads.DownloadSessionUnavailableException
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ProfileBoundMediaDataSourceTest {
    private data class Snapshot(val credentials: String?, val cookie: String?, val range: String?)

    @Test fun dashSegmentPreservesTheRangeAndDoesNotForwardAuthorizationAcrossOrigins() {
        val remote = TransferLoopbackFixture()
        val observed = LinkedBlockingQueue<Snapshot>()
        try {
            remote.start { request ->
                observed.add(Snapshot(request.header("Authorization"), request.header("Cookie"), request.header("Range")))
                TransferReply("206 Partial Content", mapOf("Content-Range" to "bytes 2-4/7"), byteArrayOf(3, 4, 5))
            }
            val remoteUrl = remote.origin + "/segment"
            val source = ProfileBoundMediaDataSource.factory(
                "http://127.0.0.1:1/manifest.mpd",
                mapOf("Authorization" to "Bearer fixture", "Cookie" to "must-not-be-sent"),
                { requested -> if (requested == remoteUrl) "session=from-work" else null },
                browserProfileBound = true,
            ).createDataSource()
            try {
                val spec = DataSpec(Uri.parse(remoteUrl), 2L, 3L)
                assertEquals(3L, source.open(spec))
                val buffer = ByteArray(3)
                var size = 0
                while (size < buffer.size) {
                    val n = source.read(buffer, size, buffer.size - size)
                    assertTrue(n > 0)
                    size += n
                }
                assertArrayEquals(byteArrayOf(3, 4, 5), buffer)
                assertEquals(C.RESULT_END_OF_INPUT, source.read(buffer, 0, 1))
            } finally { source.close() }
            assertEquals(Snapshot(null, "session=from-work", "bytes=2-4"), observed.poll(1, TimeUnit.SECONDS))
        } finally { remote.close() }
    }

    @Test fun missingProfileSessionDoesNotFallBackToDefaultCookies() {
        assertThrows(DownloadSessionUnavailableException::class.java) {
            ProfileBoundMediaDataSource.factory("https://example.test/manifest.mpd", emptyMap(), null, true)
        }
    }

    @Test fun ignoredSeekRangeFailsInsteadOfPresentingTheWrongBytes() {
        val remote = TransferLoopbackFixture()
        try {
            remote.start { TransferReply(body = byteArrayOf(1, 2, 3)) }
            val url = remote.origin + "/segment"
            val source = ProfileBoundMediaDataSource.factory(url, emptyMap(), { null }, true).createDataSource()
            try {
                assertThrows(IOException::class.java) { source.open(DataSpec(Uri.parse(url), 2L, 1L)) }
            } finally { source.close() }
        } finally { remote.close() }
    }
}
