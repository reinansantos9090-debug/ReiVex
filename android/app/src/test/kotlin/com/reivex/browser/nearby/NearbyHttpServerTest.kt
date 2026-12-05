package com.reivex.browser.nearby

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.Inet4Address
import java.net.InetAddress
import java.security.KeyStore
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class NearbyHttpServerTest {
    private lateinit var context: Context
    private lateinit var store: NearbyTransferStore
    private lateinit var server: NearbyHttpServer
    private lateinit var host: String
    private lateinit var serverClock: AtomicLong
    private lateinit var pinnedContext: SSLContext
    private lateinit var tlsIdentity: NearbyTlsIdentity
    private var queueStatusFixture = NearbyQueueStatus(2, 3, 1, 1, 4, 2, 1, 1234)

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nearby-transfer", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.resolve("nearby/incoming").deleteRecursively()
        store = NearbyTransferStore(context)
        val catalog = NearbyShareCatalog()
        val payload = "selected fixture".toByteArray(StandardCharsets.UTF_8)
        assertNotNull(catalog.addFile("picked.txt", payload.size.toLong(), "text/plain") { ByteArrayInputStream(payload) })
        assertNotNull(catalog.addText("Shared link", "https://example.test/path"))
        serverClock = AtomicLong(1_000_000L)
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
        tlsIdentity = NearbyTlsIdentity.create(address, sslProvider = "SunJSSE", keyPairProvider = "SunEC")
        server = NearbyHttpServer(
            address = address,
            prefixLength = 8,
            allowLoopbackForTest = true,
            catalog = catalog,
            store = store,
            webPage = "<!doctype html><title>nearby fixture</title>".toByteArray(),
            tlsIdentity = tlsIdentity,
            pairingCode = "123456",
            clock = serverClock::get,
            queueStatusSnapshot = { queueStatusFixture },
        )
        pinnedContext = pinnedClientContext(tlsIdentity.certificate)
        host = "127.0.0.1:${server.port}"
    }

    @After fun tearDown() { server.close() }

    @Test fun cleartextHttpCannotReachTheTlsOnlyListener() {
        val response = runCatching {
            Socket("127.0.0.1", server.port).use { socket ->
                socket.soTimeout = 3_000
                socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: $host\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                socket.getOutputStream().flush()
                socket.getInputStream().readBytes()
            }
        }.getOrDefault(ByteArray(0))
        assertFalse(String(response, StandardCharsets.US_ASCII).startsWith("HTTP/"))
    }

    @Test fun closingServerDisconnectsAnAdmittedClientAndCanBeRepeated() {
        (pinnedContext.socketFactory.createSocket("127.0.0.1", server.port) as SSLSocket).use { client ->
            client.soTimeout = 3_000
            client.startHandshake()
            server.close()
            server.close()
            assertFalse(server.isRunning)
            val ended = try {
                client.inputStream.read() == -1
            } catch (_: SSLException) {
                true
            } catch (_: java.net.SocketException) {
                true
            }
            assertTrue("The admitted connection must be closed, not left waiting for its HTTP request.", ended)
        }
    }

    @Test fun wrongPinAndWrongHostFailDuringTlsBeforeAnyHttpRequest() {
        val otherIdentity = NearbyTlsIdentity.create(
            InetAddress.getByName("127.0.0.1") as Inet4Address,
            sslProvider = "SunJSSE",
            keyPairProvider = "SunEC",
        )
        val wrongPin = pinnedClientContext(otherIdentity.certificate)
        org.junit.Assert.assertThrows(SSLException::class.java) {
            request("GET", "/", headers = mapOf("Host" to host), context = wrongPin)
        }
        org.junit.Assert.assertThrows(SSLException::class.java) {
            request("GET", "/", headers = mapOf("Host" to host), targetHost = "localhost")
        }
    }

    @Test fun loopbackPairingListsOffersStreamsTicketUploadsAndStoresHistory() {
        val page = request("GET", "/", headers = mapOf("Host" to host))
        assertEquals(200, page.status)
        assertTrue(String(page.body, StandardCharsets.UTF_8).contains("nearby fixture"))

        val previousPairingToken = server.pairingToken
        val previousPairingCode = server.pairingCode
        assertEquals(43, previousPairingToken.length)
        val pairBody = JSONObject().put("code", previousPairingToken).put("deviceName", "Laptop").toString().toByteArray()
        val paired = request("POST", "/api/pair", pairBody,
            mapOf("Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json"))
        assertEquals(200, paired.status)
        val session = JSONObject(String(paired.body, StandardCharsets.UTF_8))
        val token = session.getString("token")
        assertTrue(token.length >= 40)
        assertNotEquals(previousPairingToken, server.pairingToken)
        assertNotEquals(previousPairingCode, server.pairingCode)
        val auth = "Bearer $token"

        val replay = request("POST", "/api/pair", JSONObject().put("code", previousPairingToken)
            .put("deviceName", "Replay").toString().toByteArray(), mapOf(
                "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
            ))
        assertEquals(403, replay.status)

        val offers = request("GET", "/api/offers", headers = mapOf(
            "Host" to host, "Authorization" to auth, "Sec-Fetch-Site" to "same-origin",
        ))
        assertEquals("GET without Origin is allowed with Host, Bearer and same-origin fetch metadata", 200, offers.status)
        val items = JSONObject(String(offers.body, StandardCharsets.UTF_8)).getJSONArray("items")
        val fileId = (0 until items.length()).map { items.getJSONObject(it) }.first { it.optString("kind") == "file" }.getString("id")

        val ticketResponse = request("POST", "/api/offers/$fileId/ticket", headers = mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth, "Content-Length" to "0",
        ))
        assertEquals(200, ticketResponse.status)
        val ticketPath = JSONObject(String(ticketResponse.body, StandardCharsets.UTF_8)).getString("url")
        val download = request("GET", ticketPath, headers = mapOf("Host" to host, "Sec-Fetch-Site" to "same-origin"))
        assertEquals(200, download.status)
        assertArrayEquals("selected fixture".toByteArray(), download.body)
        val secondUse = request("GET", ticketPath, headers = mapOf("Host" to host))
        assertEquals(410, secondUse.status)

        val bytes = "incoming bytes".toByteArray()
        val upload = request("POST", "/api/upload", bytes, mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth,
            "Content-Type" to "application/octet-stream", "X-File-Name" to "..%2Fprivate%2Fhello.txt",
        ))
        assertEquals(201, upload.status)
        val received = store.receivedFiles().single()
        assertEquals("hello.txt", received.name)
        assertArrayEquals(bytes, received.file.readBytes())

        val text = "https://shared.example/once"
        val textResponse = request("POST", "/api/text", text.toByteArray(), mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth, "Content-Type" to "text/plain; charset=utf-8",
        ))
        assertEquals(201, textResponse.status)
        val textEntry = store.history().single { it.direction == "incoming" && it.kind == "link" }
        assertNull(textEntry.text)
        assertEquals(text, store.textForExplicitUserAction(textEntry.id))
        assertTrue(store.history().any { it.direction == "outgoing" && it.name == "picked.txt" })

        val revocationTicket = request("POST", "/api/offers/$fileId/ticket", headers = mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth, "Content-Length" to "0",
        ))
        assertEquals(200, revocationTicket.status)
        val ticketPathAfterRevoke = JSONObject(String(revocationTicket.body, StandardCharsets.UTF_8)).getString("url")
        assertTrue(server.revoke(session.getString("deviceId")))
        val invalidatedTicket = request("GET", ticketPathAfterRevoke, headers = mapOf("Host" to host))
        assertEquals(410, invalidatedTicket.status)
        val revoked = request("GET", "/api/offers", headers = mapOf("Host" to host, "Authorization" to auth))
        assertEquals(401, revoked.status)
        assertFalse(server.currentSessions().any { it.deviceName == "Laptop" })
    }

    @Test fun peerDisconnectRevokesItsSessionOnTheHost() {
        val paired = request("POST", "/api/pair", JSONObject().put("code", "123456")
            .put("deviceName", "Phone").toString().toByteArray(), mapOf(
                "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
            ))
        val token = JSONObject(String(paired.body, StandardCharsets.UTF_8)).getString("token")
        val auth = "Bearer $token"
        val closed = request("POST", "/api/disconnect", headers = mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth, "Content-Length" to "0",
        ))
        assertEquals(200, closed.status)
        assertEquals(401, request("GET", "/api/offers", headers = mapOf("Host" to host, "Authorization" to auth)).status)
        assertTrue(server.currentSessions().isEmpty())
    }

    @Test fun queueStatusRequiresPerSessionConsentAndIsThrottledAndRevocable() {
        val paired = request("POST", "/api/pair", JSONObject().put("code", "123456")
            .put("deviceName", "Peer fixture").toString().toByteArray(), mapOf(
                "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
            ))
        assertEquals(200, paired.status)
        val result = JSONObject(String(paired.body, StandardCharsets.UTF_8))
        val token = result.getString("token")
        val sessionId = result.getString("deviceId")
        val headers = mapOf("Host" to host, "Authorization" to "Bearer $token", "Sec-Fetch-Site" to "same-origin")

        val deniedByDefault = request("GET", "/api/v1/queue-status", headers = headers)
        assertEquals(403, deniedByDefault.status)
        assertFalse(server.currentSessions().single().queueStatusAllowed)

        assertTrue(server.setQueueStatusAllowed(sessionId, true))
        assertTrue(server.currentSessions().single().queueStatusAllowed)
        val first = request("GET", "/api/v1/queue-status", headers = headers)
        assertEquals(200, first.status)
        val json = JSONObject(String(first.body, StandardCharsets.UTF_8))
        assertEquals(1, json.getInt("version"))
        assertEquals(2, json.getInt("active"))
        assertEquals(1234, json.getLong("bytesPerSecond"))
        assertEquals(setOf("version", "active", "queued", "finishing", "paused", "completed", "failed", "cancelled", "bytesPerSecond"), json.keys().asSequence().toSet())
        assertEquals(429, request("GET", "/api/v1/queue-status", headers = headers).status)

        serverClock.addAndGet(5_000L)
        assertEquals(200, request("GET", "/api/v1/queue-status", headers = headers).status)
        assertTrue(server.setQueueStatusAllowed(sessionId, false))
        assertEquals(403, request("GET", "/api/v1/queue-status", headers = headers).status)
        assertTrue(server.setQueueStatusAllowed(sessionId, true))
        assertTrue(server.revoke(sessionId))
        assertEquals(401, request("GET", "/api/v1/queue-status", headers = headers).status)

        val newPair = request("POST", "/api/pair", JSONObject().put("code", server.pairingCode)
            .put("deviceName", "New peer").toString().toByteArray(), mapOf(
                "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
            ))
        assertEquals(200, newPair.status)
        val newToken = JSONObject(String(newPair.body, StandardCharsets.UTF_8)).getString("token")
        assertEquals(403, request("GET", "/api/v1/queue-status", headers = mapOf(
            "Host" to host, "Authorization" to "Bearer $newToken", "Sec-Fetch-Site" to "same-origin",
        )).status)

        val expiredAt = server.currentSessions().single().id
        server.setQueueStatusAllowed(expiredAt, true)
        serverClock.addAndGet(NearbySecurityPolicy.SESSION_LIFETIME_MS + 1)
        assertEquals(401, request("GET", "/api/v1/queue-status", headers = mapOf(
            "Host" to host, "Authorization" to "Bearer $newToken", "Sec-Fetch-Site" to "same-origin",
        )).status)
    }

    @Test fun serverRejectsCrossSiteGetMissingPostOriginAndWrongHost() {
        val paired = request("POST", "/api/pair", JSONObject().put("code", "123456").put("deviceName", "Phone").toString().toByteArray(), mapOf(
            "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
        ))
        val auth = "Bearer " + JSONObject(String(paired.body, StandardCharsets.UTF_8)).getString("token")

        val crossSite = request("GET", "/api/offers", headers = mapOf(
            "Host" to host, "Authorization" to auth, "Sec-Fetch-Site" to "cross-site",
        ))
        assertEquals(403, crossSite.status)
        val wrongOriginPost = request("POST", "/api/text", "x".toByteArray(), mapOf(
            "Host" to host, "Authorization" to auth, "Content-Type" to "text/plain",
        ))
        assertEquals(403, wrongOriginPost.status)
        val wrongHost = request("GET", "/", headers = mapOf("Host" to "attacker.example"))
        assertEquals(421, wrongHost.status)
    }

    @Test fun invalidPairingAttemptsAreRateLimited() {
        repeat(5) {
            val result = request("POST", "/api/pair", JSONObject().put("code", "000000").put("deviceName", "x").toString().toByteArray(), mapOf(
                "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
            ))
            assertEquals(403, result.status)
        }
        val blocked = request("POST", "/api/pair", JSONObject().put("code", "123456").put("deviceName", "Phone").toString().toByteArray(), mapOf(
            "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
        ))
        assertEquals(429, blocked.status)
    }

    @Test fun downloadTicketExpiresAfterItsShortWindow() {
        val paired = request("POST", "/api/pair", JSONObject().put("code", "123456").put("deviceName", "Phone").toString().toByteArray(), mapOf(
            "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
        ))
        val auth = "Bearer " + JSONObject(String(paired.body, StandardCharsets.UTF_8)).getString("token")
        val list = request("GET", "/api/offers", headers = mapOf("Host" to host, "Authorization" to auth))
        val item = JSONObject(String(list.body, StandardCharsets.UTF_8)).getJSONArray("items").getJSONObject(0)
        val fileId = if (item.optString("kind") == "file") item.getString("id") else JSONObject(String(list.body, StandardCharsets.UTF_8)).getJSONArray("items").getJSONObject(1).getString("id")
        val ticket = request("POST", "/api/offers/$fileId/ticket", headers = mapOf(
            "Host" to host, "Origin" to "https://$host", "Authorization" to auth, "Content-Length" to "0",
        ))
        assertEquals(200, ticket.status)
        val path = JSONObject(String(ticket.body, StandardCharsets.UTF_8)).getString("url")
        serverClock.addAndGet(46_000L)
        assertEquals(410, request("GET", path, headers = mapOf("Host" to host)).status)
    }

    @Test fun pairingCodeExpiresAfterItsShortWindow() {
        serverClock.addAndGet(NearbySecurityPolicy.PAIR_CODE_LIFETIME_MS + 1)
        val expired = request("POST", "/api/pair", JSONObject().put("code", "123456").put("deviceName", "Phone").toString().toByteArray(), mapOf(
            "Host" to host, "Origin" to "https://$host", "Content-Type" to "application/json",
        ))
        assertEquals(403, expired.status)
    }

    private data class Response(val status: Int, val body: ByteArray)

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        headers: Map<String, String>,
        context: SSLContext = pinnedContext,
        targetHost: String = "127.0.0.1",
    ): Response {
        (context.socketFactory.createSocket(targetHost, server.port) as SSLSocket).use { socket ->
            socket.soTimeout = 3_000
            socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            socket.startHandshake()
            val payload = body ?: ByteArray(0)
            val head = buildString {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                headers.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
                if (headers.keys.none { it.equals("Content-Length", true) }) append("Content-Length: ").append(payload.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(StandardCharsets.US_ASCII)
            socket.getOutputStream().apply { write(head); write(payload); flush() }
            val responseBytes = socket.getInputStream().readBytes()
            val split = responseBytes.indexOfHeaderEnd()
            require(split >= 0) { "HTTP response did not include its header terminator" }
            val headerText = String(responseBytes, 0, split, StandardCharsets.US_ASCII)
            val status = headerText.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull()
                ?: error("HTTP response has no status: $headerText")
            val bodyStart = split + 4
            return Response(status, responseBytes.copyOfRange(bodyStart, responseBytes.size))
        }
    }

    private fun pinnedClientContext(certificate: java.security.cert.X509Certificate): SSLContext {
        val pins = KeyStore.getInstance("JKS", "SUN")
        pins.load(null, null)
        pins.setCertificateEntry("nearby-pin", certificate)
        val trustManagers = TrustManagerFactory.getInstance("PKIX", "SunJSSE").apply { init(pins) }
        return SSLContext.getInstance("TLS", "SunJSSE").apply { init(null, trustManagers.trustManagers, null) }
    }

    private fun ByteArray.indexOfHeaderEnd(): Int {
        for (index in 0 until size - 3) {
            if (this[index] == 13.toByte() && this[index + 1] == 10.toByte() &&
                this[index + 2] == 13.toByte() && this[index + 3] == 10.toByte()) return index
        }
        return -1
    }
}
