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

    @Test fun sparseCheckpointIgnoresDifferentEntityAndOutOfBoundsBeforeReadingStorage() {
        val saved = JSONObject()
        val digest = "a".repeat(64)
        val tag = "\"fixture\""
        SparseHttpCheckpoint(20L, 5L, digest, tag).apply {
            record(8, byteArrayOf(1, 2, 3, 4), 2, 2)
            store(saved)
        }
        val map = saved.getJSONObject(SPARSE_HTTP_CHECKPOINT)
        var reads = 0
        val mustNotRead: (Long, ByteArray, Int, Int) -> Int = { _, _, _, _ -> reads++; -1 }
        assertTrue(SparseHttpCheckpoint.restore(map, 20, 5, digest, "\"changed\"", 2, 20, mustNotRead).isEmpty())
        assertTrue(SparseHttpCheckpoint.restore(map, 20, 6, digest, tag, 2, 20, mustNotRead).isEmpty())
        assertTrue(SparseHttpCheckpoint.restore(map, 20, 5, digest, tag, 2, 9, mustNotRead).isEmpty())
        assertEquals(0, reads)
    }

    @Test fun resumedProgressiveDownloadSkipsOnlySparsePartsWithMatchingDigests() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString()
        val part = 128 * 1024
        val data = ByteArray(7 * part).also { java.util.Random(389).nextBytes(it) }
        val prefix = part.toLong()
        val known = "\"fixture\""
        val generation = 3L
        DownloadRangeWindowTest.Loopback(data, part, AtomicLong(prefix)).use { server ->
            val resource = DownloadStore.digest(ResolvedDownloadResource.key(server.url, server.url).toByteArray())
            val row = JSONObject().put("id", id).put("name", "fixture.mp4").put("state", "DOWNLOADING")
                .put("bytes", prefix).put("total", data.size).put("generation", generation)
                .put("validator", known).put("rangeFallbackResource", resource)
            SparseHttpCheckpoint(data.size.toLong(), generation, resource, known).apply {
                record(3L * part, data.copyOfRange(3 * part, 4 * part), prefix, prefix)
                record(5L * part, data.copyOfRange(5 * part, 6 * part), prefix, prefix)
                store(row)
            }
            assertTrue(SparseHttpCheckpoint.canKeep(row))
            ReiVexDownloadsDatabase(app).use { database ->
                database.transaction { connection ->
                    connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                        put("id", id); put("data", row.toString())
                    })
                }
            }
            val store = DownloadStore(app)
            val target = DownloadTransferFile(app, store, id)
            target.legacyFile.writeBytes(data.copyOfRange(0, part) + ByteArray(6 * part))
            java.io.RandomAccessFile(target.legacyFile, "rw").use {
                it.seek(3L * part); it.write(data, 3 * part, part)
                // The other interval was modified outside the app after checkpoint.
                it.seek(5L * part)
                it.write(data.copyOfRange(5 * part, 6 * part).also { bytes -> bytes[0] = (bytes[0].toInt() xor 1).toByte() })
                it.fd.sync()
            }
            val session = ProgressiveDownloadSession(
                ProgressiveMediaKey(id, 0L), android.net.Uri.parse("content://test/$id"),
                refreshObserved = { ProgressiveObservedState("DOWNLOADING", generation, data.size.toLong()) },
                readerFactory = { target.openReader() },
            )
            session.configure(generation, data.size.toLong(), rangeSafe = true, initialCommittedPrefix = prefix)
            assertTrue(DownloadRanges.receive(app, store, id, server.url, emptyMap(), target, prefix,
                data.size.toLong(), known, 3, DownloadGlobalLimiter { android.os.SystemClock.elapsedRealtime() },
                expectedResource = server.url, progressiveSession = session, progressiveBlockBytes = part.toLong(),
                inspectionGeneration = generation, savedSparse = row.getJSONObject(SPARSE_HTTP_CHECKPOINT)))
            assertEquals(listOf(1L, 2L, 4L, 5L, 6L).map { it * part }, server.requests.map { it.offset }.sorted())
            assertArrayEquals(data, target.legacyFile.readBytes())
            assertEquals(data.size.toLong(), store.get(id)?.bytes)
            assertFalse(store.get(id)!!.json.has(SPARSE_HTTP_CHECKPOINT))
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
