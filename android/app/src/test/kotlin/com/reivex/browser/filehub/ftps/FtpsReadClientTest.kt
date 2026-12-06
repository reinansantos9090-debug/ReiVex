package com.reivex.browser.filehub.ftps

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FtpsReadClientTest {
    private val expected = byteArrayOf(3, 7, 9)

    @Test fun protectedReadUsesOnlyTheReviewedPathAndFinishesBeforeSuccess() {
        Fixture(expected).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                val output = ByteArrayOutputStream()
                val file = runBlocking {
                    assertEquals(listOf(FtpsFolder("Diretório"), FtpsFile("sample.bin", 3, "20261205150000")),
                        client.connect("fixture-user", "fixture-secret"))
                    val entry = client.list(listOf("Diretório")).filterIsInstance<FtpsFile>().single()
                    client.fetch(listOf("Diretório"), entry, output)
                    entry
                }
                assertEquals("sample.bin", file.name)
                assertArrayEquals(expected, output.toByteArray())
                assertEquals(listOf("AUTH", "USER", "PASS", "PBSZ", "PROT", "TYPE",
                    "CWD", "PWD", "EPSV", "MLSD",
                    "CWD", "PWD", "EPSV", "MLSD",
                    "CWD", "PWD", "EPSV", "MLSD", "EPSV", "RETR"), server.verbs())
                // Data listeners accept only loopback and the fixture's verified server identity.
                assertEquals(4, server.dataPeers().size)
                assertTrue(server.dataPeers().all(InetAddress::isLoopbackAddress))
            }
        }
    }

    @Test fun pacedFetchHonorsReadBudgetWithOneOutstandingBuffer() = runBlocking {
        Fixture(expected).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                val file = client.connect("fixture-user", "fixture-secret")
                    .filterIsInstance<FtpsFile>().single()
                val output = ByteArrayOutputStream()
                val observedMaximum = mutableListOf<Int>()
                var delivered = 0
                client.fetchPaced(emptyList(), file, permittedReadSize = { maximum ->
                    assertEquals(observedMaximum.size, delivered)
                    observedMaximum += maximum
                    1
                }) { buffer, count ->
                    assertEquals(1, count)
                    yield()
                    output.write(buffer, 0, count)
                    delivered++
                }
                assertEquals(listOf(3, 2, 1), observedMaximum)
                assertArrayEquals(expected, output.toByteArray())
                assertEquals(listOf("AUTH", "USER", "PASS", "PBSZ", "PROT", "TYPE",
                    "CWD", "PWD", "EPSV", "MLSD",
                    "CWD", "PWD", "EPSV", "MLSD", "EPSV", "RETR"), server.verbs())
                assertEquals(3, server.dataPeers().size)
            }
        }
    }

    @Test fun cancelledPacingClosesDataAndControlWhileSuspendedInConsumer() {
        cancellationClosesTransports(awaitingConsumer = true)
    }

    @Test fun cancelledPacedReadClosesDataAndControlWhileSocketIsBlocked() {
        cancellationClosesTransports(awaitingConsumer = false)
    }

    private fun cancellationClosesTransports(awaitingConsumer: Boolean) = runBlocking {
        Fixture(expected, waitForClientAfterFirstByte = true).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                val file = client.connect("fixture-user", "fixture-secret")
                    .filterIsInstance<FtpsFile>().single()
                val waiting = CompletableDeferred<Unit>()
                var readBudgetRequests = 0
                var completed = false
                val transfer = launch {
                    client.fetchPaced(emptyList(), file, permittedReadSize = {
                        if (++readBudgetRequests == 2 && !awaitingConsumer) waiting.complete(Unit)
                        1
                    }) { _, count ->
                        assertEquals(1, count)
                        if (awaitingConsumer) {
                            waiting.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    completed = true
                }
                withTimeout(4_000) {
                    waiting.await()
                    if (!awaitingConsumer) {
                        // The fixture never sends the remaining bytes. Let the read start so
                        // cancellation must interrupt the socket rather than skip a pending read.
                        delay(150)
                        assertTrue(transfer.isActive)
                    }
                    transfer.cancelAndJoin()
                }
                assertTrue(server.awaitClientClose())
                assertTrue(server.awaitControlClose())
                assertTrue(transfer.isCancelled)
                assertFalse(completed)
            }
        }
    }

    @Test fun wrongHostnameStopsBeforeUserOrPassword() {
        Fixture(expected, wrongHostname = true).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                assertProblem(FtpsProblem.TLS) { client.connect("fixture-user", "fixture-secret") }
            }
            assertEquals(listOf("AUTH"), server.verbs())
        }
    }

    @Test fun explicitTlsRejectionDoesNotFallbackToPlainFtp() {
        Fixture(expected, refuseTls = true).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                assertProblem(FtpsProblem.TLS) { client.connect("fixture-user", "fixture-secret") }
            }
            assertEquals(listOf("AUTH"), server.verbs())
        }
    }

    @Test fun dataCertificateMustMatchTheVerifiedControlCertificate() {
        // Both leaf certificates are valid for the exact same IP and their CA
        // is trusted solely by this fixture. Only control/data binding fails.
        Fixture(expected, differentDataCertificate = true).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                assertProblem(FtpsProblem.TLS) { client.connect("fixture-user", "fixture-secret") }
            }
            assertEquals(1, server.dataPeers().size)
            assertEquals("MLSD", server.verbs().last())
            assertFalse("RETR" in server.verbs())
        }
    }

    @Test fun shortOrOversizedTransferCannotBePublished() {
        for (bytes in listOf(byteArrayOf(3, 7), byteArrayOf(3, 7, 9, 10))) {
            Fixture(bytes).use { server ->
                FtpsReadClient(server.endpoint(), server.trust).use { client ->
                    val file = runBlocking { client.connect("fixture-user", "fixture-secret") }
                        .filterIsInstance<FtpsFile>().single()
                    val privateStaging = ByteArrayOutputStream()
                    var published: ByteArray? = null
                    assertProblem(FtpsProblem.CHANGED) {
                        client.fetch(emptyList(), file, privateStaging)
                        published = privateStaging.toByteArray()
                    }
                    assertNull(published)
                }
            }
        }
    }

    @Test fun unsuccessfulFinalReplyIsNotSuccessEvenWhenAllBytesArrived() {
        Fixture(expected, transferCompletion = 426).use { server ->
            FtpsReadClient(server.endpoint(), server.trust).use { client ->
                val file = runBlocking { client.connect("fixture-user", "fixture-secret") }
                    .filterIsInstance<FtpsFile>().single()
                val privateStaging = ByteArrayOutputStream()
                var published: ByteArray? = null
                assertProblem(FtpsProblem.TRANSFER) {
                    client.fetch(emptyList(), file, privateStaging)
                    published = privateStaging.toByteArray()
                }
                assertArrayEquals(expected, privateStaging.toByteArray())
                assertNull(published)
            }
        }
    }

    @Test fun typedListingsAndLiteralPathsRejectAmbiguity() {
        assertNull(FtpsEndpoint.parse("ftps://localhost", "21", "/"))
        assertNull(FtpsEndpoint.parse("localhost", "70000", "/"))
        assertNull(FtpsEndpoint.parse("localhost", "21", "/safe/../outside"))
        assertNull(ftpsDirectoryPath(requireNotNull(FtpsEndpoint.parse("localhost", "21", "/safe")),
            listOf("directory", "../outside")))
        assertNull(ftpsEntryFromMlsd("type=OS.unix=slink;size=3; linked"))
        assertNull(ftpsEntryFromMlsd("type=file;size=3;size=4; duplicate.bin"))
        assertNull(ftpsEntryFromMlsd("type=file;size=3; subpath/file"))
        assertEquals(50210, parseEpsv("229 Entering Extended Passive Mode (|||50210|)."))
        assertNull(parseEpsv("229 (|1|127.0.0.1|50210|)"))
        assertFalse(ftpsPassivePort(21, 2121))
        assertFalse(ftpsPassivePort(2121, 2121))
    }

    private fun assertProblem(problem: FtpsProblem, body: suspend () -> Unit) {
        val error = assertThrows(FtpsReadException::class.java) { runBlocking { body() } }
        assertEquals(problem, error.problem)
    }

    private class Fixture(
        private val body: ByteArray,
        wrongHostname: Boolean = false,
        differentDataCertificate: Boolean = false,
        private val refuseTls: Boolean = false,
        private val transferCompletion: Int = 226,
        private val waitForClientAfterFirstByte: Boolean = false,
    ) : Closeable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val ca = HeldCertificate.Builder().commonName("FTPS Test CA").certificateAuthority(0).build()
        private val controlLeaf = newLeaf(if (wrongHostname) "wrong.example.test" else "127.0.0.1")
        private val controlTls = serverTls(controlLeaf)
        private val dataTls = if (differentDataCertificate) serverTls(newLeaf("127.0.0.1")) else controlTls
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(ca.certificate).build().sslContext()
        private val commands = Collections.synchronizedList(mutableListOf<String>())
        private val peers = Collections.synchronizedList(mutableListOf<InetAddress>())
        private val failure = AtomicReference<Throwable?>()
        private val done = CountDownLatch(1)
        private val dataClosedByClient = CountDownLatch(1)
        private val listener = listener()
        private val worker = thread(name = "ftps-local-fixture", isDaemon = true) {
            try {
                listener.accept().use(::serve)
            } catch (_: SocketException) {
                // Some failure cases close TLS while an owned fixture socket is active.
            } catch (_: SSLException) {
                check(wrongHostname || differentDataCertificate)
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                done.countDown()
            }
        }

        fun endpoint(): FtpsEndpoint = requireNotNull(FtpsEndpoint.parse("127.0.0.1", listener.localPort.toString(), "/offers"))
        fun verbs(): List<String> = synchronized(commands) { commands.toList() }
        fun dataPeers(): List<InetAddress> = synchronized(peers) { peers.toList() }
        fun awaitClientClose(): Boolean = dataClosedByClient.await(2, TimeUnit.SECONDS)
        fun awaitControlClose(): Boolean = done.await(2, TimeUnit.SECONDS)

        private fun listener() = ServerSocket(0, 4, loopback).apply { soTimeout = 5_000 }

        private fun newLeaf(alternative: String) = HeldCertificate.Builder().commonName("Local FTPS fixture")
            .addSubjectAlternativeName(alternative).signedBy(ca).build()

        private fun serverTls(leaf: HeldCertificate) =
            HandshakeCertificates.Builder().heldCertificate(leaf, ca.certificate).build().sslSocketFactory()

        private fun reply(output: OutputStream, value: String) {
            output.write((value + "\r\n").toByteArray(Charsets.UTF_8))
            output.flush()
        }

        private fun unbufferedLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next == -1) return null
                if (next == 13) {
                    check(input.read() == 10)
                    return out.toString(Charsets.UTF_8.name())
                }
                check(out.size() < 512)
                out.write(next)
            }
        }

        private fun asServer(raw: Socket, factory: javax.net.ssl.SSLSocketFactory) =
            (factory.createSocket(raw, "127.0.0.1", raw.port, true) as SSLSocket).apply {
                useClientMode = false
                soTimeout = 5_000
                startHandshake()
            }

        private fun serve(socket: Socket) {
            socket.soTimeout = 5_000
            val rawOutput = socket.getOutputStream()
            reply(rawOutput, "220 Local FTPS fixture")
            val auth = unbufferedLine(socket.getInputStream()) ?: return
            commands += auth.substringBefore(' ')
            check(auth == "AUTH TLS")
            if (refuseTls) {
                reply(rawOutput, "500 TLS unavailable")
                check(unbufferedLine(socket.getInputStream()) == null)
                return
            }
            reply(rawOutput, "234 Begin TLS")
            asServer(socket, controlTls).use { secured ->
                protectedCommands(secured.inputStream.bufferedReader(Charsets.UTF_8), secured.outputStream)
            }
        }

        private fun protectedCommands(input: BufferedReader, output: OutputStream) {
            var currentDirectory = "/offers"
            var passive: ServerSocket? = null
            var protection = false
            try {
                while (true) {
                    val command = input.readLine() ?: break
                    val method = command.substringBefore(' ')
                    commands += method
                    when (method) {
                        "USER" -> reply(output, "331 Password required")
                        "PASS" -> reply(output, "230 Login successful")
                        "PBSZ" -> { check(command == "PBSZ 0"); reply(output, "200 PBSZ OK") }
                        "PROT" -> { check(command == "PROT P"); protection = true; reply(output, "200 Protected") }
                        "TYPE" -> { check(command == "TYPE I"); reply(output, "200 Binary") }
                        "CWD" -> {
                            currentDirectory = command.substringAfter(' ')
                            check(currentDirectory in setOf("/offers", "/offers/Diretório"))
                            reply(output, "250 Directory changed")
                        }
                        "PWD" -> reply(output, "257 \"$currentDirectory\" current")
                        "EPSV" -> {
                            check(protection && passive == null)
                            passive = listener()
                            reply(output, "229 Entering Extended Passive Mode (|||${passive.localPort}|)")
                        }
                        "MLSD", "RETR" -> {
                            check(protection)
                            if (method == "RETR") check(command == "RETR sample.bin")
                            val next = checkNotNull(passive)
                            passive = null
                            reply(output, "150 Open protected data")
                            next.use {
                                it.accept().use { accepted ->
                                    peers += accepted.inetAddress
                                    asServer(accepted, dataTls).use { data ->
                                        val result = if (method == "MLSD")
                                            ("type=file;size=3;modify=20261205150000; sample.bin\r\n" +
                                                "type=dir; Diretório\r\n").toByteArray(Charsets.UTF_8)
                                        else body
                                        if (method == "RETR" && waitForClientAfterFirstByte) {
                                            data.outputStream.write(result.first().toInt())
                                            data.outputStream.flush()
                                            try {
                                                check(data.inputStream.read() == -1)
                                            } catch (_: SocketException) {
                                                // A cancelled peer may reset instead of sending TLS close-notify.
                                            } catch (_: SSLException) {
                                                // The test still requires the protected control transport to close.
                                            }
                                            dataClosedByClient.countDown()
                                        } else {
                                            data.outputStream.write(result)
                                            data.outputStream.flush()
                                        }
                                    }
                                }
                            }
                            if (method != "RETR" || !waitForClientAfterFirstByte) {
                                reply(output, if (method == "MLSD") "226 Listing complete" else "$transferCompletion Transfer result")
                            }
                        }
                        else -> error("Unexpected fixture command: $method")
                    }
                }
            } finally {
                passive?.close()
            }
        }

        override fun close() {
            listener.close()
            assertTrue("FTPS fixture did not stop", done.await(6, TimeUnit.SECONDS))
            worker.join(500)
            failure.get()?.let { throw AssertionError("FTPS loopback fixture failed", it) }
        }
    }
}
