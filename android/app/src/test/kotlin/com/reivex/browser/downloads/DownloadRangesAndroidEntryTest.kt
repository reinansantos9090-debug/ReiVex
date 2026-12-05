package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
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
class DownloadRangesAndroidEntryTest {
    @Test fun balancedTailUsesTheSameNegotiatedEntityAndExactBytes() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        val data = ByteArray(3 * 1024 * 1024 + 17).also { java.util.Random(91).nextBytes(it) }
        val row = JSONObject().put("id", id).put("name", "fixture.bin")
            .put("state", "DOWNLOADING").put("bytes", 0).put("total", data.size)
        ReiVexDownloadsDatabase(app).use { database ->
            database.transaction { connection ->
                connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id)
                    put("data", row.toString())
                })
            }
        }
        val store = DownloadStore(app)
        val target = DownloadTransferFile(app, store, id)
        target.legacyFile.writeBytes(ByteArray(0))
        DownloadRangeWindowTest.Loopback(data, 1024 * 1024, AtomicLong()).use { server ->
            assertTrue(DownloadRanges.receive(
                app, store, id, server.url, emptyMap(), target, 0, data.size.toLong(),
                "\"fixture\"", 4, DownloadGlobalLimiter { android.os.SystemClock.elapsedRealtime() },
                expectedResource = server.url, partPreference = "4", balanceTail = true,
            ))
            assertEquals(4, server.requests.size)
            assertTrue(server.requests.all { it.validator == "\"fixture\"" })
            assertEquals(data.size.toLong(), store.get(id)?.bytes)
            assertArrayEquals(data, target.legacyFile.readBytes())
        }
    }

    @Test fun resumeWritesToTheRealTargetAndRunsCaptureProbeAtWaveCheckpoints() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        val start = 17
        val partBytes = 1024 * 1024
        val data = ByteArray(start + 4 * partBytes + 23).also { java.util.Random(27).nextBytes(it) }
        val row = JSONObject().put("id", id).put("name", "fixture.mp4")
            .put("state", "DOWNLOADING").put("bytes", start).put("total", data.size)
            .put("playerCapture", JSONObject().put("duration", 600))
        ReiVexDownloadsDatabase(app).use { database ->
            database.transaction { connection ->
                connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id)
                    put("data", row.toString())
                })
            }
        }
        val store = DownloadStore(app)
        val target = DownloadTransferFile(app, store, id)
        target.legacyFile.writeBytes(data.copyOfRange(0, start) + ByteArray(64))
        DownloadRangeWindowTest.Loopback(data, partBytes, AtomicLong(start.toLong())).use { server ->
            assertTrue(DownloadRanges.receive(
                app, store, id, server.url, emptyMap(), target, start.toLong(), data.size.toLong(),
                "\"fixture\"", 4, DownloadGlobalLimiter { android.os.SystemClock.elapsedRealtime() },
                expectedResource = server.url,
            ))
            assertEquals(data.size.toLong(), store.get(id)?.bytes)
            assertEquals(2, store.get(id)?.json?.optInt("captureProbeStage"))
            assertEquals((0L..4L).map { start + it * partBytes }, server.requests.map { it.offset }.sorted())
            assertArrayEquals(
                MessageDigest.getInstance("SHA-256").digest(data),
                MessageDigest.getInstance("SHA-256").digest(target.legacyFile.readBytes()),
            )
        }
    }
}
