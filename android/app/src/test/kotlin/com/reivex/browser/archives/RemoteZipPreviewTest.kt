package com.reivex.browser.archives

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteZipPreviewTest {
    private val url = checkNotNull(remoteZipUrl("https://downloads.example/items.zip?download=1#anchor"))
    private val tag = "\"version-a\""

    @Test fun acceptsOnlyAnExplicitHttpsLinkWithoutUserInfo() {
        assertEquals("https://downloads.example/items.zip?download=1", url.toString())
        for (input in listOf(
            "downloads.example/a.zip", "http://downloads.example/a.zip", "file:///test.zip",
            "https://user:password@downloads.example/a.zip", "https://@downloads.example/a.zip",
            "https://downloads.example/a.zip\nhttps://example.org", "https://downloads.example:0/",
            "https://downloads.example:65536/", "https://downloads.example/%xx",
        )) assertNull(input, remoteZipUrl(input))
    }

    @Test fun listsItemsInASingleRequestWhenDirectoryIsInTheTail() {
        val archive = zip(listOf("mídia/", "mídia/arquivo.txt"))
        val calls = mutableListOf<String>()
        val client = respond { request ->
            calls += checkNotNull(request.header("Range"))
            assertEquals(url, request.url)
            assertEquals("GET", request.method)
            assertEquals("identity", request.header("Accept-Encoding"))
            assertNull(request.header("If-Match"))
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            fromArchive(request, archive)
        }
        val rows = preview(client)
        assertEquals(listOf("mídia/", "mídia/arquivo.txt"), rows.map { it.name })
        assertTrue(rows.first().directory)
        assertEquals(listOf("bytes=-65557"), calls)
    }

    @Test fun fetchesOnlyTheMissingPartOfALargeDirectoryUsingIfMatch() {
        val names = (0 until 1200).map { "${it}-${"a".repeat(100)}.txt" }
        val archive = zip(names)
        val end = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
        val directory = end.getInt(archive.size - 22 + 16)
        val maxEnd = ArchiveIndex.MAX_END_BYTES
        val calls = mutableListOf<String>()
        val client = respond { request ->
            calls += checkNotNull(request.header("Range"))
            assertEquals(if (calls.size == 1) null else tag, request.header("If-Match"))
            fromArchive(request, archive)
        }
        assertEquals(names, preview(client).map { it.name })
        assertEquals(listOf("bytes=-$maxEnd", "bytes=$directory-${archive.size - maxEnd - 1}"), calls)
    }

    @Test fun savesOnlyTheIndexedStoredMemberWithTheSameValidator() = runBlocking<Unit> {
        val wanted = ByteArray(96 * 1024) { (it * 31).toByte() }
        val archive = zipStored("owned.txt", wanted, "other.txt", ByteArray(128 * 1024) { 1 })
        val seen = mutableListOf<Pair<String?, String?>>()
        val client = respond { req ->
            seen += req.header("Range") to req.header("If-Match")
            fromArchive(req, archive)
        }
        val preview = indexRemoteZipForExport(url, client)
        assertEquals("owned.txt", preview.saveName(0))
        val output = ByteArrayOutputStream()
        extractRemoteZipMember(preview, 0, output, client)
        org.junit.Assert.assertArrayEquals(wanted, output.toByteArray())
        assertEquals(listOf("bytes=-65557" to null, "bytes=0-29" to tag, "bytes=30-38" to tag,
            "bytes=39-${38 + wanted.size}" to tag), seen)
    }

    @Test fun verifiesDeflateAndRejectsMutatedPayload() = runBlocking<Unit> {
        val content = ByteArray(5500) { (it % 71).toByte() }
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        val compressedBytes = ByteArrayOutputStream()
        try {
            DeflaterOutputStream(compressedBytes, deflater).use { it.write(content) }
        } finally {
            deflater.end()
        }
        val archive = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("owned.bin").apply {
                    method = ZipEntry.DEFLATED
                    size = content.size.toLong()
                    compressedSize = compressedBytes.size().toLong()
                    crc = CRC32().apply { update(content) }.value
                })
                zip.write(content)
                zip.closeEntry()
            }
        }.toByteArray()
        val client = respond { fromArchive(it, archive) }
        val preview = indexRemoteZipForExport(url, client)
        assertEquals("owned.bin", preview.saveName(0))
        val verified = ByteArrayOutputStream()
        extractRemoteZipMember(preview, 0, verified, client)
        org.junit.Assert.assertArrayEquals(content, verified.toByteArray())
        val altered = archive.clone()
        altered[39] = (altered[39].toInt() xor 0xff).toByte()
        val failure = runCatching {
            extractRemoteZipMember(preview, 0, ByteArrayOutputStream(), respond { fromArchive(it, altered) })
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun refusesAnEntryWhenTheArchiveChangesBeforeLocalHeader() = runBlocking<Unit> {
        val archive = zipStored("mine.txt", byteArrayOf(1, 2, 3), "other.txt", byteArrayOf(5))
        val preview = indexRemoteZipForExport(url, respond { fromArchive(it, archive) })
        var calls = 0
        val source = respond { req ->
            calls++
            response(req, 412, Headers.Builder().build(), ByteArray(0).toResponseBody())
        }
        val output = ByteArrayOutputStream()
        val failure = runCatching { extractRemoteZipMember(preview, 0, output, source) }.exceptionOrNull()
        assertEquals(RemoteZipFailure.CHANGED, (failure as? RemoteZipException)?.failure)
        assertEquals(0, output.size())
        assertEquals(1, calls)
    }

    @Test fun streamedDescriptorRemainsPreviewOnly() = runBlocking<Unit> {
        val archive = zip(listOf("member.txt"))
        val preview = indexRemoteZipForExport(url, respond { fromArchive(it, archive) })
        assertEquals(listOf("member.txt"), preview.rows.map { it.name })
        assertNull(preview.saveName(0))
    }

    private fun zipStored(name: String, value: ByteArray, other: String, otherValue: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                listOf(name to value, other to otherValue).forEach { (label, bytes) ->
                    val originalCrc = CRC32().apply { update(bytes) }.value
                    zip.putNextEntry(ZipEntry(label).apply {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = originalCrc
                    })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    @Test fun rejectsFullResponsesErrorsAndRedirectsWithoutReadingTheBody() {
        val codes = mapOf(
            200 to RemoteZipFailure.RANGE_UNSUPPORTED,
            416 to RemoteZipFailure.RANGE_UNSUPPORTED,
            412 to RemoteZipFailure.CHANGED,
            302 to RemoteZipFailure.REDIRECT,
            403 to RemoteZipFailure.ACCESS_DENIED,
            503 to RemoteZipFailure.SERVER,
        )
        for ((code, reason) in codes) {
            var calls = 0
            var reads = 0
            val probe = observedBody { reads++; -1L }
            val knownHeaders = Headers.Builder().add("Location", "https://other.example/get").build()
            val client = respond { request ->
                calls++
                response(request, code, knownHeaders, probe)
            }
            val error = assertThrows(RemoteZipException::class.java) { preview(client) }
            assertEquals(reason, error.failure)
            assertEquals(code, error.status)
            assertEquals(0, reads)
            assertEquals(1, calls)
        }
    }

    @Test fun rejectsMalformedEncodedMultipartOrUnstableRangesBeforeReading() {
        val cases = listOf(
            mapOf("Content-Range" to "bytes 2-21/22") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Range" to "bytes 0-20/22") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Range" to "bytes 0-21/*") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Range" to "bytes 0-21/9999999999999999999") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Encoding" to "gzip") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Type" to "multipart/byteranges; boundary=x") to RemoteZipFailure.INVALID_RANGE,
            mapOf("Content-Length" to "23") to RemoteZipFailure.INVALID_RANGE,
            mapOf("ETag" to "W/\"version-a\"") to RemoteZipFailure.NO_STRONG_VALIDATOR,
            mapOf("ETag" to "unquoted") to RemoteZipFailure.NO_STRONG_VALIDATOR,
            mapOf("ETag" to "\"combined\", \"value\"") to RemoteZipFailure.NO_STRONG_VALIDATOR,
        )
        for ((changes, expected) in cases) {
            val fields = mapOf("Content-Range" to "bytes 0-21/22", "ETag" to tag) + changes
            var reads = 0
            val failure = assertThrows(RemoteZipException::class.java) {
                preview(respond { response(it, 206, headers(fields), observedBody { reads++; -1L }) })
            }
            assertEquals(fields.toString(), expected, failure.failure)
            assertEquals(0, reads)
        }
        val noTag = respond { response(it, 206, headers(mapOf("Content-Range" to "bytes 0-21/22"))) }
        assertEquals(RemoteZipFailure.NO_STRONG_VALIDATOR,
            assertThrows(RemoteZipException::class.java) { preview(noTag) }.failure)
        val duplicate = headers(mapOf("Content-Range" to "bytes 0-21/22", "ETag" to tag))
            .newBuilder().add("ETag", tag).build()
        val duplicateTag = respond { response(it, 206, duplicate) }
        assertEquals(RemoteZipFailure.NO_STRONG_VALIDATOR,
            assertThrows(RemoteZipException::class.java) { preview(duplicateTag) }.failure)
    }

    @Test fun rejectsChangedTagOrTotalBetweenExactRanges() {
        val archive = zip((0 until 1200).map { "${it}-${"x".repeat(100)}.txt" })
        for (changeTag in listOf(false, true)) {
            var calls = 0
            val client = respond { request ->
                calls++
                val ordinary = fromArchive(request, archive)
                if (calls == 1) ordinary else {
                    assertEquals(tag, request.header("If-Match"))
                    val builder = ordinary.newBuilder()
                    if (changeTag) builder.header("ETag", "\"version-b\"")
                    else builder.header("Content-Range",
                        checkNotNull(ordinary.header("Content-Range")).substringBeforeLast('/') + "/${archive.size + 1}")
                    builder.build()
                }
            }
            assertEquals(RemoteZipFailure.CHANGED,
                assertThrows(RemoteZipException::class.java) { preview(client) }.failure)
            assertEquals(2, calls)
        }
    }

    @Test fun rejectsTruncatedOrOverlongResponsesEvenWithoutContentLength() {
        val archive = zip(emptyList())
        for (length in listOf(archive.size - 1, archive.size + 1)) {
            var remaining = length
            val body = observedBody { sink ->
                if (remaining == 0) -1L else {
                    val count = remaining
                    sink.write(archive.copyOf(count))
                    remaining = 0
                    count.toLong()
                }
            }
            val client = respond { request ->
                response(request, 206, headers(mapOf("Content-Range" to "bytes 0-21/22", "ETag" to tag)), body)
            }
            assertEquals(RemoteZipFailure.INVALID_RANGE,
                assertThrows(RemoteZipException::class.java) { preview(client) }.failure)
        }
    }

    @Test fun neverFetchesOversizedDirectoryAndRejectsInvalidZip() {
        val oversized = zip(listOf("arquivo"))
        ByteBuffer.wrap(oversized).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(oversized.size - 22 + 12, ArchiveIndex.MAX_DIRECTORY_BYTES + 1)
        var calls = 0
        val client = respond { request -> calls++; fromArchive(request, oversized) }
        assertThrows(ArchivePreviewLimit::class.java) { preview(client) }
        assertEquals(1, calls)
        assertThrows(IOException::class.java) {
            preview(respond { request -> fromArchive(request, ByteArray(30)) })
        }
    }

    @Test fun cancellationStopsTheInFlightCall() = runBlocking {
        val started = CountDownLatch(1)
        val sawCancellation = AtomicBoolean(false)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(10)
            sawCancellation.set(chain.call().isCanceled())
            throw IOException("Stopped")
        }.build()
        val job = launch { previewRemoteZip(url, client) }
        assertTrue(withContext(Dispatchers.IO) { started.await(2, TimeUnit.SECONDS) })
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(sawCancellation.get())
    }

    private fun preview(client: Call.Factory) = runBlocking { previewRemoteZip(url, client) }

    private fun respond(handler: (Request) -> Response): Call.Factory =
        OkHttpClient.Builder().addInterceptor { handler(it.request()) }.build()

    private fun fromArchive(request: Request, archive: ByteArray): Response {
        val spec = checkNotNull(request.header("Range")).removePrefix("bytes=")
        val (first, last) = if (spec.startsWith("-")) {
            maxOf(0, archive.size - spec.removePrefix("-").toInt()) to (archive.size - 1)
        } else {
            spec.substringBefore('-').toInt() to spec.substringAfter('-').toInt()
        }
        val bytes = archive.copyOfRange(first, last + 1)
        val fields = headers(mapOf("Content-Range" to "bytes $first-$last/${archive.size}", "ETag" to tag,
            "Content-Length" to bytes.size.toString()))
        return response(request, 206, fields, bytes.toResponseBody())
    }

    private fun headers(values: Map<String, String>): Headers = Headers.Builder().apply {
        values.forEach { (name, value) -> add(name, value) }
    }.build()

    private fun response(request: Request, code: Int, fields: Headers, body: ResponseBody = byteArrayOf().toResponseBody()) =
        Response.Builder().request(request).code(code).protocol(Protocol.HTTP_1_1)
            .message("Test").headers(fields).body(body).build()

    private fun observedBody(read: (Buffer) -> Long): ResponseBody = object : ResponseBody() {
        private val data = object : Source {
            override fun read(sink: Buffer, byteCount: Long) = read(sink)
            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }.buffer()

        override fun contentType(): MediaType? = null
        override fun contentLength() = -1L
        override fun source(): BufferedSource = data
    }

    private fun zip(names: List<String>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                if (!name.endsWith('/')) zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }
}
