package com.reivex.browser.downloads

import android.app.Application
import android.net.Uri
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class DirectDownloadFormatEngineTest {
    private data class FileCase(val name: String, val mime: String, val headerNamed: Boolean)
    private val cases = listOf(
        FileCase("clip.mp4", "video/mp4", false),
        FileCase("clip.mkv", "video/x-matroska", false),
        FileCase("clip.webm", "video/webm", true),
        FileCase("clip.avi", "video/x-msvideo", true),
        FileCase("tone.m4a", "audio/mp4", true),
        FileCase("tone.wav", "audio/wav", false),
        FileCase("tone.flac", "audio/flac", true),
        FileCase("tone.ogg", "audio/ogg", true),
        FileCase("tone.aac", "audio/aac", false),
        FileCase("tone.mp3", "audio/mpeg", true),
        FileCase("pixel.png", "image/png", false),
        FileCase("pixel.jpg", "image/jpeg", true),
        FileCase("pixel.gif", "image/gif", false),
        FileCase("pixel.webp", "image/webp", true),
        FileCase("page.pdf", "application/pdf", false),
        FileCase("article.epub", "application/epub+zip", true),
        FileCase("bundle.zip", "application/zip", false),
        FileCase("bundle.rar", "application/vnd.rar", true),
        FileCase("bundle.7z", "application/x-7z-compressed", false),
        FileCase("report.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", true),
        FileCase("sample.apk", "application/vnd.android.package-archive", false),
        FileCase("package.apkm", "application/zip", true),
        FileCase("package.apks", "application/zip", false),
        FileCase("package.xapk", "application/zip", true),
    )

    @Test fun typeSignaturesDoNotGuessAnIsoVideoOrAnEbmlSubtype() {
        assertEquals("webm", DirectDownloadContainerEvidence.specificType(read("clip.webm"))?.extension)
        assertEquals("mkv", DirectDownloadContainerEvidence.specificType(read("clip.mkv"))?.extension)
        assertEquals("avi", DirectDownloadContainerEvidence.specificType(read("clip.avi"))?.extension)
        assertEquals("m4a", DirectDownloadContainerEvidence.specificType(read("tone.m4a"))?.extension)
        assertEquals("ogg", DirectDownloadContainerEvidence.specificType(read("tone.ogg"))?.extension)
        assertNull(DirectDownloadContainerEvidence.specificType(
            byteArrayOf(0,0,0,20) + "ftypisom".toByteArray() + ByteArray(8),
        ))
        assertNull(DirectDownloadContainerEvidence.specificType(
            byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte()) + ByteArray(16),
        ))
    }

    private fun read(name: String): ByteArray = requireNotNull(
        javaClass.getResourceAsStream("/download-format-fixtures/$name"),
    ).use { it.readBytes() }

    private fun sha(bytes: ByteArray, algorithm: String = "SHA-256") =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    private class Endpoint(private val respond: (String, Map<String, String>, Socket) -> Unit) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val failures = ConcurrentLinkedQueue<Throwable>()
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val request = input.readLine().orEmpty().split(' ')
                        if (request.size < 2) return@use
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = input.readLine()?.takeIf { it.isNotEmpty() } ?: break
                            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                        }
                        respond(request[1], headers, socket)
                    }
                } catch (failure: Exception) {
                    if (!server.isClosed) failures.add(failure)
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(3_000)
        }
    }

    @Test fun directFilesAcrossTwoServersKeepTheirNamesAndBytesAndRejectBadDigest() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(context, codec)
        val requestAuth = ConcurrentLinkedQueue<String>()
        val input = cases.associateWith { read(it.name) }
        val cdn = Endpoint { path, headers, socket ->
            val index = path.substringAfterLast('/').toInt()
            val case = cases[index % cases.size]
            val bytes = input.getValue(case)
            headers["authorization"]?.let { requestAuth.add(it) }
            val mime = if (case.headerNamed) case.mime else "application/octet-stream"
            val named = if (case.headerNamed) "Content-Disposition: attachment; filename*=UTF-8''${case.name}\r\n" else ""
            val length = if (case.name == "tone.aac") "" else "Content-Length: ${bytes.size}\r\n"
            socket.getOutputStream().apply {
                write(("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\n${named}${length}" +
                    "ETag: \"fixture-$index\"\r\nConnection: close\r\n\r\n").toByteArray())
                write(bytes)
                flush()
            }
        }
        val origin = Endpoint { path, _, socket ->
            val index = path.substringAfter("/download/").substringBefore('/').toInt()
            socket.getOutputStream().apply {
                write(("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${cdn.port}/opaque/$index\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                flush()
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            val renamedMkv = "meu-video.bin"
            val rows = (cases + cases.first() + cases[1]).mapIndexed { index, case ->
                val manuallyRenamed = index == cases.size + 1
                val basename = if (manuallyRenamed) renamedMkv else if (case.headerNamed) "file.bin" else case.name
                val url = "http://127.0.0.1:${origin.port}/download/$index/$basename"
                val isMetalink = index >= cases.size
                val algorithm = if (isMetalink) "SHA-512" else "SHA-256"
                val expected = if (index == cases.size) "0".repeat(128) else sha(input.getValue(case), algorithm)
                store.enqueue(url, basename, "", expected, algorithm,
                    if (isMetalink) emptyMap() else mapOf("Authorization" to "Basic fixture"),
                    automaticName = !manuallyRenamed, recordQueueActivity = false,
                    metalinkSources = if (isMetalink) listOf(url) else emptyList())
            }
            withTimeout(25_000) { DownloadEngine(context, store).run({}) }
            for ((index, case) in cases.withIndex()) {
                val item = requireNotNull(store.get(rows[index].id))
                assertEquals("${case.name}: ${item.json.optString("message")}", "COMPLETE", item.state)
                assertEquals(case.name, item.name)
                val output = File(requireNotNull(Uri.parse(item.output).path))
                assertArrayEquals(case.name, input.getValue(case), output.readBytes())
            }
            val corrupted = requireNotNull(store.get(rows[cases.size].id))
            assertEquals("CORRUPT", corrupted.state)
            assertTrue(corrupted.output.isBlank())
            val manuallyRenamed = requireNotNull(store.get(rows.last().id))
            assertEquals("COMPLETE", manuallyRenamed.state)
            assertEquals(renamedMkv, manuallyRenamed.name)
            assertArrayEquals(input.getValue(cases[1]), File(requireNotNull(Uri.parse(manuallyRenamed.output).path)).readBytes())
            assertTrue("Credentials must not cross ports/origins", requestAuth.isEmpty())
        } finally {
            origin.close()
            cdn.close()
            assertTrue(origin.failures.toString(), origin.failures.isEmpty())
            assertTrue(cdn.failures.toString(), cdn.failures.isEmpty())
            ShadowStatFs.unregisterStats(store.directory)
        }
    }
}
