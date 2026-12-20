package com.reivex.browser.downloads

import android.app.Application
import android.net.Uri
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadUnvalidatedRecoveryTest {
    @Test fun temporaryResponsePreservesOldPrefixAndItsGeneration() = runBlocking {
        val fixture = negotiate(Mode.TEMPORARY)
        assertEquals("WAITING", fixture.item.state)
        assertEquals(503, fixture.item.json.optInt("lastHttpStatus"))
        assertEquals(1024L, fixture.item.bytes)
        assertEquals(3L, fixture.item.generation)
        assertArrayEquals(fixture.oldBytes, fixture.savedBytes)
    }

    @Test fun acceptedFullResponseReplacesUnverifiedPrefixRatherThanMixingBytes() = runBlocking {
        // The resume range is asked first; a server that answers 200
        // instead of 206 indicates the prefix cannot be appended to, so
        // the whole body replaces it rather than mixing bytes.
        val fixture = negotiate(Mode.WHOLE)
        assertEquals(fixture.item.json.optString("message"), "COMPLETE", fixture.item.state)
        assertEquals(4L, fixture.item.generation)
        assertArrayEquals(fixture.replacement, fixture.savedBytes)
    }

    @Test fun exact206WithMatchingTotalAppendsToUnvalidatedPrefix() = runBlocking {
        // No validator was ever given, but the 206 starts exactly at the
        // saved offset and repeats the exact total: keep the prefix
        // instead of restarting from zero.
        val fixture = negotiate(Mode.RESUME)
        assertEquals(fixture.item.json.optString("message"), "COMPLETE", fixture.item.state)
        assertEquals(3L, fixture.item.generation)
        assertArrayEquals(
            fixture.oldBytes + fixture.replacement.copyOfRange(1024, fixture.replacement.size),
            fixture.savedBytes,
        )
    }

    private enum class Mode { TEMPORARY, WHOLE, RESUME }

    private data class Fixture(
        val item: DownloadItem, val oldBytes: ByteArray, val replacement: ByteArray, val savedBytes: ByteArray,
    )

    private suspend fun negotiate(mode: Mode): Fixture {
        val app = RuntimeEnvironment.getApplication()
        val store = DownloadStore(app, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val oldBytes = ByteArray(1024) { 0x55.toByte() }
        val replacement = ByteArray(4096) { (it % 251).toByte() }
        val acknowledgement = AtomicReference<List<String>?>()
        ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { listener ->
            listener.soTimeout = 10_000
            val serverError = AtomicReference<Exception?>()
            val server = thread(isDaemon = true) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5000
                        val reader = socket.getInputStream().bufferedReader()
                        acknowledgement.set(generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).toList())
                        val output = socket.getOutputStream()
                        when (mode) {
                            Mode.WHOLE -> {
                                output.write(("HTTP/1.1 200 OK\r\nContent-Length: ${replacement.size}\r\n" +
                                    "Content-Type: application/octet-stream\r\nConnection: close\r\n\r\n").toByteArray())
                                output.write(replacement)
                            }
                            Mode.RESUME -> {
                                val tail = replacement.copyOfRange(oldBytes.size, replacement.size)
                                output.write(("HTTP/1.1 206 Partial Content\r\nContent-Length: ${tail.size}\r\n" +
                                    "Content-Range: bytes ${oldBytes.size}-${replacement.size - 1}/${replacement.size}\r\n" +
                                    "Content-Type: application/octet-stream\r\nConnection: close\r\n\r\n").toByteArray())
                                output.write(tail)
                            }
                            Mode.TEMPORARY -> output.write(("HTTP/1.1 503 Service Unavailable\r\n" +
                                "Retry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                        }
                        output.flush()
                    }
                } catch (error: Exception) {
                    serverError.set(error)
                }
            }
            try {
                ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
                val item = store.enqueue(
                    "http://127.0.0.1:${listener.localPort}/no-validator", "test.bin", "", "", "SHA-256",
                    emptyMap(), recordQueueActivity = false,
                )
                store.partial(item.id).writeBytes(oldBytes)
                store.mutate(item.id) { it.put("bytes", oldBytes.size).put("total", replacement.size).put("generation", 3) }
                withTimeout(20_000) { DownloadEngine(app, store).run({}) }
                server.join(2_000)
                assertEquals(null, serverError.get())
                val request = checkNotNull(acknowledgement.get())
                assertTrue(request.first().startsWith("GET "))
                // The saved prefix is resumed by range, without inventing
                // an If-Range validator the server never gave.
                assertTrue(request.any {
                    it.equals("Range: bytes=${oldBytes.size}-", ignoreCase = true)
                })
                assertTrue(request.none { it.startsWith("If-Range:", ignoreCase = true) })
                val after = checkNotNull(store.get(item.id))
                val saved = if (after.state == "COMPLETE")
                    File(checkNotNull(Uri.parse(after.output).path)) else store.partial(item.id)
                return Fixture(after, oldBytes, replacement, saved.readBytes())
            } finally {
                listener.close()
                server.join(2_000)
                ShadowStatFs.unregisterStats(store.directory)
            }
        }
    }
}
