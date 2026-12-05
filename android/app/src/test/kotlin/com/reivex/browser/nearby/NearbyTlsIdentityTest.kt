package com.reivex.browser.nearby

import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Real JSSE handshakes, outside Robolectric. Match the app's provider-selected EC generation:
 * Robolectric can install Bouncy Castle ahead of SunEC in the shared test JVM, and forcing
 * SunEC's generator while EC parameters come from Bouncy Castle fails before TLS starts.
 */
class NearbyTlsIdentityTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    @Test fun certificateIsSelfSignedHasAnIpSanAndExportsOnlyThePublicCertificate() {
        val identity = newIdentity()
        val certificate = identity.certificate
        certificate.checkValidity()
        certificate.verify(certificate.publicKey)
        assertTrue(certificate.subjectAlternativeNames.orEmpty().any { it.firstOrNull() == 7 && it.getOrNull(1) == "127.0.0.1" })
        assertTrue(identity.fingerprint.matches(Regex("[0-9a-f]{64}")))
        assertTrue(identity.certificatePem.startsWith("-----BEGIN CERTIFICATE-----"))
        assertFalse(identity.certificatePem.contains("PRIVATE KEY"))
    }

    @Test fun exactPinAndIpSanCompleteARealTlsHandshake() {
        val identity = newIdentity()
        val peerHandshakeSucceeded = connect(identity, identity.certificate, "127.0.0.1")
        assertTrue(peerHandshakeSucceeded)
    }

    @Test fun differentPinAndHostnameAreRejectedBeforeAnHttpRequestCanBeSent() {
        val identity = newIdentity()
        val differentIdentity = newIdentity()
        assertNotEquals(identity.fingerprint, differentIdentity.fingerprint)

        assertFalse(connect(identity, differentIdentity.certificate, "127.0.0.1"))
        assertFalse(connect(identity, identity.certificate, "localhost"))
    }

    @Test fun plainHttpGetsNoHttpResponseFromTheTlsListener() {
        val identity = newIdentity()
        val server = identity.newServerSocket().apply {
            bind(InetSocketAddress(loopback, 0), 2)
            soTimeout = 3_000
        }
        val executor = Executors.newSingleThreadExecutor()
        val accepted = executor.submit<Boolean> {
            try {
                (server.accept() as SSLSocket).use { it.startHandshake() }
                true
            } catch (_: Exception) {
                false
            }
        }
        try {
            val response = runCatching {
                Socket(loopback, server.localPort).use { socket ->
                    socket.soTimeout = 3_000
                    socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    socket.getOutputStream().flush()
                    socket.getInputStream().readBytes()
                }
            }.getOrDefault(ByteArray(0))
            assertFalse(String(response, StandardCharsets.US_ASCII).startsWith("HTTP/"))
            assertFalse(accepted.get(4, TimeUnit.SECONDS))
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    private fun connect(identity: NearbyTlsIdentity, pinnedCertificate: X509Certificate, hostName: String): Boolean {
        val server = identity.newServerSocket().apply {
            bind(InetSocketAddress(loopback, 0), 2)
            soTimeout = 3_000
        }
        val executor = Executors.newSingleThreadExecutor()
        val accepted = executor.submit<Boolean> {
            try {
                (server.accept() as SSLSocket).use { it.startHandshake() }
                true
            } catch (_: Exception) {
                false
            }
        }
        try {
            val client = pinnedContext(pinnedCertificate).socketFactory
                .createSocket(Socket(loopback, server.localPort), hostName, server.localPort, true) as SSLSocket
            client.soTimeout = 3_000
            client.sslParameters = client.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            return try {
                client.use { it.startHandshake() }
                accepted.get(4, TimeUnit.SECONDS)
            } catch (_: SSLException) {
                false
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    private fun pinnedContext(certificate: X509Certificate): SSLContext {
        val pins = KeyStore.getInstance("JKS", "SUN")
        pins.load(null, null)
        pins.setCertificateEntry("nearby-pin", certificate)
        val trustManagers = TrustManagerFactory.getInstance("PKIX", "SunJSSE").apply { init(pins) }
        return SSLContext.getInstance("TLS", "SunJSSE").apply { init(null, trustManagers.trustManagers, null) }
    }

    private fun newIdentity(): NearbyTlsIdentity =
        NearbyTlsIdentity.create(loopback, sslProvider = "SunJSSE")
}
