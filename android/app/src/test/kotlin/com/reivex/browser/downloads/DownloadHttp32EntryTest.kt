package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadHttp32EntryTest {
    @Test fun sameVerifiedBytesInWavesAndRollingAt32() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val partBytes = 512 * 1024
        val prefix = 23
        val data = ByteArray(prefix + 34 * partBytes + 17)
            .also { java.util.Random(32).nextBytes(it) }
        val digest = MessageDigest.getInstance("SHA-256")
        val expectedHash = digest.digest(data).toList()
        for (rolling in listOf(false, true)) {
            val id = UUID.randomUUID().toString()
            val row = JSONObject().put("id", id).put("name", "test.bin")
                .put("state", "DOWNLOADING").put("bytes", prefix).put("total", data.size)
            ReiVexDownloadsDatabase(app).use { database ->
                database.transaction {
                    it.insertOrThrow("native_downloads", null, ContentValues().apply {
                        put("id", id)
                        put("data", row.toString())
                    })
                }
            }
            val store = DownloadStore(app)
            val target = DownloadTransferFile(app, store, id)
            target.legacyFile.writeBytes(data.copyOf(prefix))
            val start = prefix.toLong()
            DownloadRangeWindowTest.Loopback(data, partBytes, AtomicLong(start)).use { server ->
                assertTrue(DownloadRanges.receive(
                    app, store, id, server.url, emptyMap(), target, start, data.size.toLong(),
                    "\"fixture\"", 32, DownloadGlobalLimiter(android.os.SystemClock::elapsedRealtime),
                    expectedResource = server.url, partPreference = "4", rolling = rolling,
                ))
                val offsets = server.requests.map { it.offset }.sorted()
                assertEquals((0L..34L).map { start + it * partBytes }, offsets)
                assertTrue(server.peakRequests.get() <= 32)
                assertEquals(data.size.toLong(), store.get(id)?.bytes)
                assertEquals(expectedHash, digest.digest(target.legacyFile.readBytes()).toList())
            }
        }
    }
}
