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
                    metalinkSources = if (isMetalink) MetalinkSourceSelection(listOf(url)) else null)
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
    @Test fun opaqueExternalHandoffKeepsFirstGetEvenWhenServerAdvertisesRanges() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(context, codec)
        val payload = ByteArray(5 * 1024 * 1024) { (it % 251).toByte() }
        val requests = ConcurrentLinkedQueue<Map<String, String>>()
        val cdn = Endpoint { _, headers, socket ->
            requests.add(headers)
            val accepted = requests.size == 1 && headers["range"] == null
            socket.getOutputStream().apply {
                if (accepted) {
                    write(("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\n" +
                        "Content-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\n" +
                        "ETag: \"single-use-fixture\"\r\nConnection: close\r\n\r\n").toByteArray())
                    write(payload)
                } else write("HTTP/1.1 410 Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                flush()
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            ReiVexPreferences(context).setPreference("downloads.connections", "32")
            val row = store.enqueue("http://127.0.0.1:${cdn.port}/opaque?ticket=fixture",
                "sample.bin", "", sha(payload), "SHA-256", emptyMap(),
                recordQueueActivity = false, externalHeaderReview = true)
            assertTrue(row.json.optBoolean(EXTERNAL_HTTP_HANDOFF))
            withTimeout(20_000) { DownloadEngine(context, store).run({}) }
            val result = requireNotNull(store.get(row.id))
            assertEquals(result.json.optString("message"), "COMPLETE", result.state)
            assertEquals(1, requests.size)
            assertNull(requests.single()["range"])
            assertArrayEquals(payload, File(requireNotNull(Uri.parse(result.output).path)).readBytes())
        } finally {
            cdn.close()
            ShadowStatFs.unregisterStats(store.directory)
            ReiVexPreferences(context).setPreference("downloads.connections", "4")
        }
    }

    @Test fun interruptedMetalinkDownloadsVerifyTheSavedPrefixAndTheCompletedFile() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(context, codec)
        val payload = "abcdefghijklmn".toByteArray()
        val pieces = requireNotNull(MetalinkPieces.create(payload.size.toLong(), 4, "SHA-256",
            payload.toList().chunked(4).map { sha(it.toByteArray()) }))
        val alternateRequests = ConcurrentLinkedQueue<Pair<String, Map<String, String>>>()
        val primary = Endpoint { _, _, socket ->
            socket.getOutputStream().apply {
                write(("HTTP/1.1 200 OK\r\nContent-Length: 14\r\nETag: \"primary\"\r\n" +
                    "Content-Type: application/octet-stream\r\nConnection: close\r\n\r\n").toByteArray())
                write(payload, 0, 10)
                flush()
            }
        }
        val retryTags = mapOf("retry-strong" to "\"alternate\"", "retry-weak" to "W/\"alternate\"", "retry-missing" to null)
        val alternate = Endpoint { path, headers, socket ->
            val firstRequest = alternateRequests.none { it.first == path }
            alternateRequests.add(path to headers)
            val name = path.removePrefix("/")
            val tag = if (name in retryTags) retryTags[name] else "\"alternate\""
            val etag = tag?.let { "ETag: $it\r\n" }.orEmpty()
            val range = headers["range"]
            val start = when {
                path == "/full-response" -> 0
                range == "bytes=8-13" -> 8
                range == "bytes=4-13" -> 4
                range == "bytes=10-" -> 10
                else -> 0
            }
            val bytes = payload.copyOfRange(start, payload.size)
            if (path == "/bad-suffix") bytes[bytes.lastIndex] = 0
            val status = if (start > 0) "206 Partial Content" else "200 OK"
            val contentRange = if (start > 0) "Content-Range: bytes $start-13/14\r\n" else ""
            socket.getOutputStream().apply {
                write(("HTTP/1.1 $status\r\n${contentRange}Content-Length: ${bytes.size}\r\n" +
                    "Content-Type: application/octet-stream\r\n${etag}Connection: close\r\n\r\n").toByteArray())
                write(bytes, 0, if (firstRequest && name in retryTags) 2 else bytes.size)
                flush()
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            ReiVexPreferences(context).setPreference(DOWNLOAD_RETRY_MINIMUM_SECONDS, "60")
            val cases = listOf("intact", "tampered", "bad-suffix", "full-response") + retryTags.keys
            val rows = cases.associateWith { name ->
                val source = "http://127.0.0.1:${primary.port}/$name"
                store.enqueue(source, "$name.bin", "", sha(payload), "SHA-256", emptyMap(),
                    detectedSize = payload.size.toLong(), recordQueueActivity = false,
                    metalinkSources = MetalinkSourceSelection(
                        listOf(source, "http://127.0.0.1:${alternate.port}/$name"), pieces))
            }
            withTimeout(15_000) { DownloadEngine(context, store).run({}) }
            assertTrue(alternateRequests.isEmpty())
            for ((name, row) in rows) {
                val waiting = requireNotNull(store.get(row.id))
                assertEquals("WAITING", waiting.state)
                assertEquals(1, waiting.json.optInt("metalinkMirrorIndex"))
                assertEquals(10L, waiting.bytes)
                assertTrue(waiting.json.optLong("nextAttempt") > System.currentTimeMillis())
                if (name == "tampered") java.io.RandomAccessFile(store.partial(row.id), "rw").use {
                    it.seek(5)
                    it.write('X'.code)
                }
                // Cross the scheduled backoff without waiting for wall time.
                store.mutate(row.id) { it.put("nextAttempt", 0L) }
            }
            withTimeout(15_000) { DownloadEngine(context, store).run({}) }
            assertEquals(cases.size, alternateRequests.size)
            val actual = alternateRequests.toList().toMap()
            assertEquals(cases.map { "/$it" }.toSet(), actual.keys)
            assertEquals("bytes=8-13", actual["/intact"]?.get("range"))
            assertEquals("bytes=4-13", actual["/tampered"]?.get("range"))
            assertEquals("bytes=8-13", actual["/bad-suffix"]?.get("range"))
            assertEquals("bytes=8-13", actual["/full-response"]?.get("range"))
            assertTrue(actual.values.all { headers -> listOf("if-range", "authorization", "cookie", "referer")
                .none(headers::containsKey) })
            for (name in retryTags.keys) {
                val waiting = requireNotNull(store.get(rows.getValue(name).id))
                assertEquals("WAITING", waiting.state)
                assertEquals(1, waiting.json.optInt("metalinkMirrorIndex"))
                assertEquals(10L, waiting.bytes)
                assertEquals(name, name != "retry-strong", waiting.json.optBoolean(METALINK_RECHECK_PREFIX))
                if (name == "retry-strong") {
                    assertEquals("\"alternate\"", waiting.json.optString("validator"))
                    assertEquals(DownloadStore.digest("http://127.0.0.1:${alternate.port}/$name".toByteArray()),
                        waiting.json.optString("rangeFallbackResource"))
                }
                store.mutate(waiting.id) { it.put("nextAttempt", 0L) }
            }
            withTimeout(15_000) { DownloadEngine(context, store).run({}) }
            val retries = alternateRequests.toList().drop(cases.size).toMap()
            assertEquals(retryTags.keys.map { "/$it" }.toSet(), retries.keys)
            assertEquals("bytes=10-", retries.getValue("/retry-strong")["range"])
            assertEquals("\"alternate\"", retries.getValue("/retry-strong")["if-range"])
            for (name in listOf("retry-weak", "retry-missing")) {
                assertEquals("bytes=8-13", retries.getValue("/$name")["range"])
                assertNull(retries.getValue("/$name")["if-range"])
            }
            assertTrue(retries.values.all { headers ->
                listOf("authorization", "cookie", "referer").none(headers::containsKey)
            })
            for (name in listOf("intact", "tampered", "full-response") + retryTags.keys) {
                val item = requireNotNull(store.get(rows.getValue(name).id))
                assertEquals(item.json.optString("message"), "COMPLETE", item.state)
                assertArrayEquals(payload, File(requireNotNull(Uri.parse(item.output).path)).readBytes())
            }
            val corrupt = requireNotNull(store.get(rows.getValue("bad-suffix").id))
            assertEquals("CORRUPT", corrupt.state)
            assertTrue(corrupt.output.isBlank())
        } finally {
            primary.close()
            alternate.close()
            assertTrue(primary.failures.toString(), primary.failures.isEmpty())
            assertTrue(alternate.failures.toString(), alternate.failures.isEmpty())
            ShadowStatFs.unregisterStats(store.directory)
        }
    }

}
