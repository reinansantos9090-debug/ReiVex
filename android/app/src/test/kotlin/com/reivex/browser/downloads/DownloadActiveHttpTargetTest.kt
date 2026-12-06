package com.reivex.browser.downloads

import android.app.Application
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadActiveHttpTargetTest {
    @get:Rule val temporary = TemporaryFolder()
    private val tag = "\"fixture-v1\""
    private val resource = "fixture-resolved-resource"
    private val size = 48L

    private fun row() = JSONObject().put("id", "fixture").put("state", "DOWNLOADING")
        .put("generation", 3L).put("signature", "fixture-owner").put("total", size)
        .put("validator", tag).put("rangeFallbackResource", resource).put("bytes", 1L)
        .put("speed", 32).put("attempts", 2).put("nextAttempt", 133L)
        .put(DOWNLOAD_SERVER_RETRY_UNTIL, 135L)

    private fun checkpoint(
        row: JSONObject = row(), ordinary: Boolean = true, status: Int = 206,
        end: Long? = size, total: Long = size, validator: String? = tag, key: String? = resource,
    ) = DownloadHttpTargetCheckpoint.forResponse(ordinary, status, end, total, validator, key, DownloadItem(row))

    @Test fun meterFailureOldSamplesAndElapsedDeadlinesDoNotStopAnything() {
        val gate = DownloadActiveHttpTarget()
        val reached = DownloadTrafficBudgetStatus(deferUntil = 1_000L)
        gate.update(false, reached, 50L)
        assertFalse(gate.shouldHold(51L) { 900L })
        gate.update(true, reached, 50L)
        assertTrue(gate.shouldHold(51L) { 999L })
        assertFalse(gate.shouldHold(2_551L) { 999L })
        assertFalse(gate.shouldHold(51L) { 1_000L })
        assertFalse(gate.shouldHold(49L) { 999L })
        gate.update(true, reached.copy(unavailable = true), 60L)
        assertFalse(gate.shouldHold(61L) { 900L })
        gate.update(true, DownloadTrafficBudgetStatus(), 61L)
        assertFalse(gate.shouldHold(62L) { 900L })
    }

    @Test fun onlyACompleteNegotiated206WithStrongProofCanHoldAnIncompletePrefix() {
        assertNull(checkpoint(ordinary = false))
        assertNull(checkpoint(status = 200))
        assertNull(checkpoint(end = size - 1))
        assertNull(checkpoint(end = null))
        assertNull(checkpoint(total = -1L))
        assertNull(checkpoint(validator = "W/$tag"))
        assertNull(checkpoint(validator = "Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(checkpoint(key = null))
        val proof = requireNotNull(checkpoint())
        assertFalse(proof.canHold(0L))
        assertTrue(proof.canHold(size - 1L))
        assertFalse(proof.canHold(size))
    }

    @Test fun confirmsOnlyTheSyncedPrefixAndPreservesNormalRetryIdentity() {
        val bytes = ByteArray(11) { it.toByte() }
        val staging = temporary.newFile()
        RandomAccessFile(staging, "rw").use { it.write(bytes); it.fd.sync() }
        val current = row()
        val proof = requireNotNull(checkpoint(current))
        assertTrue(proof.commit(current, staging.length()))
        assertArrayEquals(bytes, staging.readBytes())
        assertEquals("QUEUED", current.getString("state"))
        assertEquals(11L, current.getLong("bytes"))
        assertEquals(0, current.getInt("speed"))
        assertEquals(2, current.getInt("attempts"))
        assertEquals(133L, current.getLong("nextAttempt"))
        assertEquals(135L, current.getLong(DOWNLOAD_SERVER_RETRY_UNTIL))
        assertEquals(3L, current.getLong("generation"))
        assertEquals(tag, current.getString("validator"))
        assertEquals(resource, current.getString("rangeFallbackResource"))
        assertEquals("fixture-owner", current.getString("signature"))
        assertTrue(listOf(DownloadItem(current)).filteredForHttpTarget(DownloadTrafficBudgetStatus(deferUntil = 1_000L)).isEmpty())
        assertEquals(1, listOf(DownloadItem(current)).filteredForHttpTarget(DownloadTrafficBudgetStatus()).size)
    }

    @Test fun aSyncedPrefixResumesFromTheExactByteOnAControlled206Server() {
        val expected = ByteArray(size.toInt()) { (it * 39).toByte() }
        val requests = mutableListOf<Pair<String?, String?>>()
        val failure = AtomicReference<Throwable>()
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 4_000 }
        val worker = thread(isDaemon = true) {
            runCatching {
                repeat(2) {
                    server.accept().use { socket ->
                        socket.soTimeout = 4_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        check(reader.readLine().startsWith("GET "))
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val header = reader.readLine()?.takeIf(String::isNotBlank) ?: break
                            headers[header.substringBefore(':').lowercase(java.util.Locale.ROOT)] =
                                header.substringAfter(':').trim()
                        }
                        val range = headers["range"]
                        val validator = headers["if-range"]
                        requests += range to validator
                        val offset = requireNotNull(range).removePrefix("bytes=").substringBefore('-').toInt()
                        val head = "HTTP/1.1 206 Partial Content\r\n" +
                            "ETag: $tag\r\nContent-Range: bytes $offset-${expected.lastIndex}/$size\r\n" +
                            "Content-Length: ${expected.size - offset}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply {
                            write(head.toByteArray(Charsets.ISO_8859_1))
                            write(expected, offset, expected.size - offset)
                            flush()
                        }
                    }
                }
            }.onFailure(failure::set)
        }
        val staging = temporary.newFile()
        staging.writeBytes(expected.copyOf(4))
        val current = row().put("bytes", 4L)
        val proof = requireNotNull(checkpoint(current))
        val url = "http://127.0.0.1:${server.localPort}/fixture.bin"
        fun request(offset: Long, count: Int?): ByteArray {
            val connection = DownloadHttp.connect(url, emptyMap(), offset, tag, readTimeoutMs = 4_000)
            try {
                assertEquals(206, connection.responseCode)
                assertEquals(tag, connection.getHeaderField("ETag"))
                return connection.inputStream.use { input ->
                    if (count == null) input.readBytes()
                    else ByteArray(count).also { java.io.DataInputStream(input).readFully(it) }
                }
            } finally {
                connection.disconnect()
            }
        }
        try {
            val prefix = request(4L, 15)
            RandomAccessFile(staging, "rw").use { it.seek(4L); it.write(prefix); it.fd.sync() }
            assertTrue(proof.commit(current, staging.length()))
            val recorded = current.getLong("bytes")
            assertEquals(19L, recorded)
            staging.appendBytes(request(recorded, null))
            assertArrayEquals(expected, staging.readBytes())
        } finally {
            server.close()
            worker.join(5_000)
        }
        assertFalse(worker.isAlive)
        assertNull(failure.get())
        assertEquals(listOf("bytes=4-" to tag, "bytes=19-" to tag), requests)
    }

    @Test fun userPauseCancelAndChangedIdentityCannotBeOverwritten() {
        val proof = requireNotNull(checkpoint())
        val paused = row().put("state", "PAUSED").put("message", "pausa do usuário")
        assertTrue(proof.commit(paused, 8L))
        assertEquals("PAUSED", paused.getString("state"))
        assertEquals("pausa do usuário", paused.getString("message"))
        val invalid = listOf(row().put("state", "CANCELLED"), row().put("generation", 4L),
            row().put("signature", "replaced"), row().put("transferUri", "content://other/2"),
            row().put("destination", "content://other/tree"), row().put("restart", true),
            row().put("bytes", 9L), row().put("validator", "new"), row().put("hls", true),
            row().put(DOWNLOAD_SFTP_SOURCE, true), row().put(SPARSE_HTTP_CHECKPOINT, JSONObject()))
        for (candidate in invalid) {
            val before = candidate.toString()
            assertFalse(proof.commit(candidate, 8L))
            assertEquals(before, candidate.toString())
        }
    }
}
