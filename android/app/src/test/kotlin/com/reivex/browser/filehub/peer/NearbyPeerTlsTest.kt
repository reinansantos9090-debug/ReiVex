package com.reivex.browser.filehub.peer

import java.io.File
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NearbyPeerTlsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun withServer(certIp: String, test: (Int, String, AtomicInteger) -> Unit) {
        val ks = File(temp.newFolder(), "ephemeral.p12")
        val javaHome = File(System.getProperty("java.home"))
        val tool = File(javaHome, "bin/keytool").takeIf(File::isFile) ?: File(javaHome, "bin/keytool.exe")
        val password = "test-fixture"
        val command = ProcessBuilder(tool.path, "-genkeypair", "-alias", "test", "-keyalg", "EC", "-groupname", "secp256r1",
            "-storetype", "PKCS12", "-keystore", ks.path, "-storepass", password, "-keypass", password,
            "-dname", "CN=Local test", "-ext", "SAN=IP:$certIp", "-validity", "3", "-noprompt")
            .redirectErrorStream(true).start()
        assertTrue(command.inputStream.bufferedReader().use { it.readText() }, command.waitFor() == 0)
        val keys = KeyStore.getInstance("PKCS12").apply { ks.inputStream().use { load(it, password.toCharArray()) } }
        val pin = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("test").encoded)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm(), "SunJSSE").apply { init(keys, password.toCharArray()) }
        val ssl = SSLContext.getInstance("TLS", "SunJSSE").apply { init(manager.keyManagers, null, null) }
        val calls = AtomicInteger()
        val connected = CountDownLatch(1)
        (ssl.serverSocketFactory.createServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) as SSLServerSocket).use { listener ->
            listener.soTimeout = 3_000
            val child = thread(isDaemon = true) {
                try {
                    (listener.accept() as SSLSocket).use { socket ->
                        socket.soTimeout = 8_000
                        socket.startHandshake()
                        val reader = socket.inputStream.bufferedReader(Charsets.UTF_8)
                        val request = reader.readLine() ?: return@use
                        if (request.startsWith("POST /api/pair ")) calls.incrementAndGet()
                        var length = 0
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", ignoreCase = true))
                                length = header.substringAfter(':').trim().toIntOrNull()?.coerceIn(0, 1024) ?: 0
                        }
                        repeat(length) { reader.read() }
                        val body = """{"token":"${"a".repeat(43)}"}"""
                        val reply = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        socket.outputStream.write(reply.toByteArray(Charsets.US_ASCII))
                        socket.outputStream.flush()
                    }
                } catch (error: java.io.IOException) {
                    // A peer that fails certificate checks closes without sending HTTP.
                } finally {
                    connected.countDown()
                }
            }
            try { test(listener.localPort, pin, calls); assertTrue(connected.await(5, TimeUnit.SECONDS)) }
            finally {
                listener.close()
                child.join(500)
            }
        }
    }

    private fun address(port: Int, pin: String) = NearbyPeerAddress(
        HttpUrl.Builder().scheme("https").host("127.0.0.1").port(port).build(), pin, null,
    )

    private fun pairingStatus(address: NearbyPeerAddress): Int {
        val client = nearbyPinnedHttpClient(address)
        try {
            val request = Request.Builder().url(address.url.resolve("/api/pair")!!)
                .post("""{"code":"123456","deviceName":"Fixture"}""".toRequestBody()).build()
            return client.newCall(request).execute().use { it.code }
        } finally {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
        }
    }

    @Test fun validatesTheExactCertificateBeforeSendingPairingHeaders() {
        withServer("127.0.0.1") { port, pin, calls ->
            assertEquals(200, pairingStatus(address(port, pin)))
            assertEquals(1, calls.get())
        }
    }

    @Test fun rejectsCertificatePinMismatchWithoutSendingHttp() {
        withServer("127.0.0.1") { port, _, calls ->
            assertThrows(SSLException::class.java) { pairingStatus(address(port, "00".repeat(32))) }
            assertEquals(0, calls.get())
        }
    }

    @Test fun rejectsWrongIpEvenWithCorrectPinWithoutSendingHttp() {
        withServer("127.0.0.2") { port, pin, calls ->
            assertThrows(SSLException::class.java) { pairingStatus(address(port, pin)) }
            assertEquals(0, calls.get())
        }
    }
}
