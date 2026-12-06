package com.reivex.browser.downloads

import java.io.Closeable
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Dns
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MetalinkVerifiedPieceFetcherTest {
    @get:Rule val temp = TemporaryFolder()

    private val bytes = "abcdEF".toByteArray()
    private val table = checkNotNull(MetalinkPieceTable.create(6, 4, "SHA-256",
        listOf(hexSha256(bytes.copyOfRange(0, 4)), hexSha256(bytes.copyOfRange(4, 6)))))

    @Test fun reviewedSourceSendsExactlyOneCleanRangeAndExposesLastPieceAfterVerification() {
        Fixture("206 Partial Content", listOf("Content-Range: bytes 4-5/6", "Content-Length: 2"), "EF").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            val result = fetch(fixture, directory)
            assertTrue(result is MetalinkVerifiedPieceFetcher.Result.Ready)
            (result as MetalinkVerifiedPieceFetcher.Result.Ready).stage.use { stage ->
                assertEquals(4L..5L, stage.range)
                assertArrayEquals("EF".toByteArray(), stage.input.readBytes())
            }
            assertEquals(0, directory.listFiles()?.size)
            val request = fixture.singleRequest()
            assertEquals("GET /video.bin?approved=fixture HTTP/1.1", request.first())
            assertTrue(request.contains("Range: bytes=4-5"))
            assertTrue(request.contains("Accept-Encoding: identity"))
            assertTrue(request.any { it.startsWith("Cache-Control:") && "no-store" in it })
            assertFalse(request.any { it.substringBefore(':').lowercase() in
                setOf("cookie", "authorization", "proxy-authorization", "referer") })
        }
    }

    @Test fun redirectAndExplicitZeroRetryDoNotProduceAFollowUp() {
        for ((status, extra) in listOf(
            "302 Found" to "Location: /another",
            "503 Service Unavailable" to "Retry-After: 0",
        )) Fixture(status, listOf("Content-Length: 0", extra), "").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            val result = fetch(fixture, directory)
            assertEquals(MetalinkVerifiedPieceFetcher.Reason.RESPONSE_REJECTED, (result as MetalinkVerifiedPieceFetcher.Result.Failed).reason)
            assertEquals(status.substringBefore(' ').toInt(), result.httpStatus)
            assertEquals(0, directory.listFiles()?.size)
            assertEquals("GET /video.bin?approved=fixture HTTP/1.1", fixture.singleRequest().first())
        }
    }

    @Test fun exposesBoundedCooldownWithoutLeakingAnOriginalHeaderOrRetrying() {
        for ((status, delay, expected) in listOf(
            Triple("503 Service Unavailable", "15", 15_000L),
            Triple("429 Too Many Requests", "17", 17_000L),
            Triple("503 Service Unavailable", "0000000000000000000000000000000000000000000000000", 0L),
            Triple("503 Service Unavailable", "99999999999999999999999", 86_400_000L),
        )) Fixture(status, listOf("Content-Length: 0", "Retry-After: $delay"), "").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            val result = fetch(fixture, directory) as MetalinkVerifiedPieceFetcher.Result.Failed
            assertEquals(expected, result.retryAfterDelayMillis)
            fixture.singleRequest()
        }
    }

    @Test fun refusesDuplicateFieldsBeforeAnyPrivateOutput() {
        Fixture("206 Partial Content", listOf("Content-Range: bytes 4-5/6", "content-range: bytes 4-5/6",
            "Content-Length: 2"), "EF").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            val result = fetch(fixture, directory) as MetalinkVerifiedPieceFetcher.Result.Failed
            assertEquals(MetalinkPieceResponsePolicy.Rejection.AMBIGUOUS_HEADER, result.responseRejection)
            assertEquals(0, directory.listFiles()?.size)
            fixture.singleRequest()
        }
    }

    @Test fun wrongBytesAndOverlongDecodedBodyNeverEscapePrivateVerifier() {
        for ((payload, reason) in listOf(
            "FF" to MetalinkVerifiedPieceStage.Rejection.HASH_MISMATCH,
            "EFF" to MetalinkVerifiedPieceStage.Rejection.EXTRA_BYTE,
        )) Fixture("206 Partial Content", listOf("Content-Range: bytes 4-5/6"), payload).use { fixture ->
            val directory = temp.newFolder().canonicalFile
            val result = fetch(fixture, directory) as MetalinkVerifiedPieceFetcher.Result.Failed
            assertEquals(MetalinkVerifiedPieceFetcher.Reason.PIECE_REJECTED, result.reason)
            assertEquals(reason, result.pieceRejection)
            assertEquals(0, directory.listFiles()?.size)
            fixture.singleRequest()
        }
    }

    @Test fun brokenBodyAndCancellationCloseTheExchangeAndDiscardPrivateData() {
        Fixture("206 Partial Content", listOf("Content-Range: bytes 4-5/6", "Content-Length: 2"), "E").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            assertEquals(MetalinkVerifiedPieceFetcher.Result.Failed(MetalinkVerifiedPieceFetcher.Reason.IO),
                fetch(fixture, directory))
            assertEquals(0, directory.listFiles()?.size)
            fixture.singleRequest()
        }
        Fixture("206 Partial Content", listOf("Content-Range: bytes 4-5/6", "Content-Length: 2"), "EF").use { fixture ->
            val directory = temp.newFolder().canonicalFile
            assertThrows(CancellationException::class.java) {
                fetch(fixture, directory) {
                    if (!directory.listFiles().isNullOrEmpty()) throw CancellationException()
                }
            }
            assertEquals(0, directory.listFiles()?.size)
            fixture.singleRequest()
        }
    }

    @Test fun unapprovedOrAmbiguousUrlAndMissingBudgetNeverCreateACall() {
        val noNetwork = Call.Factory { error("Tried to create a call without passing validation") }
        val directory = temp.newFolder().canonicalFile
        for (url in listOf(
            "http://example.org/a",
            "https://user:secret@example.org/a",
            "https://127.0.0.1/a",
            "https://[::1]/a",
            "https://localhost/a",
            "https://printer.home.arpa/a",
            "https://example.org/a#unreviewed",
            "https://example.org/a/../different",
            "https://example.org\\different/a",
        )) assertEquals(MetalinkVerifiedPieceFetcher.Result.Failed(MetalinkVerifiedPieceFetcher.Reason.SOURCE_NOT_ALLOWED),
            MetalinkVerifiedPieceFetcher.fetchWithTransport(url, setOf(url), table, 1, directory, 2, noNetwork))
        val approved = "https://example.org/a"
        assertEquals(MetalinkVerifiedPieceFetcher.Result.Failed(MetalinkVerifiedPieceFetcher.Reason.SOURCE_NOT_ALLOWED),
            MetalinkVerifiedPieceFetcher.fetchWithTransport(approved, setOf(approved + "?changed"), table, 1, directory, 2, noNetwork))
        assertEquals(MetalinkVerifiedPieceFetcher.Result.Failed(MetalinkVerifiedPieceFetcher.Reason.INSUFFICIENT_BUDGET),
            MetalinkVerifiedPieceFetcher.fetchWithTransport(approved, setOf(approved), table, 1, directory, 1, noNetwork))
    }

    @Test fun rejectsSpecialAddressesWithoutMakingAnyDnsOrNetworkCalls() {
        for (literal in listOf("0.0.0.0", "10.1.2.3", "100.64.1.1", "127.0.0.1", "169.254.1.1",
            "172.16.0.1", "192.168.0.1", "198.18.1.1", "192.0.2.1", "198.51.100.1", "203.0.113.1",
            "224.0.0.1", "255.255.255.255", "::", "::1", "::ffff:127.0.0.1", "fc00::1",
            "fe80::1", "ff02::1", "2001:db8::1", "2001::1", "2002::1", "3fff::1")) {
            assertFalse(literal, MetalinkVerifiedPieceFetcher.publicAddress(InetAddress.getByName(literal)))
        }
        assertFalse(MetalinkVerifiedPieceFetcher.publicAddress(Inet6Address.getByAddress(null,
            InetAddress.getByName("2606:4700::1111").address, 2)))
        for (literal in listOf("1.1.1.1", "8.8.8.8", "2606:4700::1111")) {
            assertTrue(literal, MetalinkVerifiedPieceFetcher.publicAddress(InetAddress.getByName(literal)))
        }
    }

    private fun fetch(fixture: Fixture, directory: java.io.File, check: () -> Unit = {}) =
        MetalinkVerifiedPieceFetcher.fetchWithTransport(
            fixture.url, setOf(fixture.url), table, 1, directory, 2, fixture.client, checkActive = check,
        )

    private fun hexSha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class Fixture(status: String, headers: List<String>, body: String) : Closeable {
        private val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("example.org").build()
        private val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        private val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        // JVM fixtures share a Gradle worker with Android/Robolectric security providers.
        // Explicit JSSE prevents a globally installed provider from changing the test socket implementation.
        private fun jsse(keys: HandshakeCertificates): SSLContext = SSLContext.getInstance("TLS", "SunJSSE").apply {
            init(arrayOf(keys.keyManager), arrayOf(keys.trustManager), null)
        }
        private val server = jsse(serverTls).serverSocketFactory.createServerSocket(0, 4, address) as SSLServerSocket
        private val requests = CopyOnWriteArrayList<List<String>>()
        private val error = AtomicReference<IOException?>()
        val url = "https://example.org:${server.localPort}/video.bin?approved=fixture"
        val client = MetalinkVerifiedPieceFetcher.clientBuilder()
            // The production fetch() cannot configure this test-only local route or test certificate.
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    check(hostname == "example.org")
                    return listOf(address)
                }
            })
            .sslSocketFactory(jsse(clientTls).socketFactory, clientTls.trustManager)
            .build()

        private val reader = thread(isDaemon = true) {
            try {
                while (!server.isClosed) {
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val request = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            .lineSequence().takeWhile { it.isNotEmpty() }.toList()
                        requests += request
                        val response = (listOf("HTTP/1.1 $status", "Connection: close") +
                            headers + listOf("", body)).joinToString("\r\n")
                        socket.getOutputStream().apply { write(response.toByteArray(Charsets.ISO_8859_1)); flush() }
                    }
                }
            } catch (e: SocketException) {
                if (!server.isClosed) error.set(e)
            } catch (e: IOException) { error.set(e) }
        }

        fun singleRequest(): List<String> {
            assertEquals(error.get()?.message, 1, requests.size)
            val request = requests.single()
            assertNotNull(request.firstOrNull())
            return request
        }

        override fun close() {
            server.close()
            reader.join(3_000)
            assertFalse(reader.isAlive)
        }
    }
}
