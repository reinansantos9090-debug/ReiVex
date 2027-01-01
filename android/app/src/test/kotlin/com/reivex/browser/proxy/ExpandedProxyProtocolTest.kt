package com.reivex.browser.proxy

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ExpandedProxyProtocolTest {
    @Test fun socks4aKeepsOriginUnresolved() {
        val config = DownloadProxyPolicy.parse("localhost", "1080", "", "", DownloadProxyProtocol.SOCKS4)
        val output = ByteArrayOutputStream()
        DownloadProxyHandshake.socks4(config, "file.invalid", 443, ByteArrayInputStream(byteArrayOf(0,90,0,0,0,0,0,0)), output)
        assertArrayEquals(byteArrayOf(4,1,1,-69,0,0,0,1,0) + "file.invalid".toByteArray() + byteArrayOf(0), output.toByteArray())
    }

    @Test fun socks5ChoosesOnlyTheExplicitAuthAndUsesRemoteDns() {
        val config = DownloadProxyPolicy.parse("localhost", "1080", "a", "b", DownloadProxyProtocol.SOCKS5)
        val output = ByteArrayOutputStream()
        DownloadProxyHandshake.socks5(config, "origin.invalid", 80,
            ByteArrayInputStream(byteArrayOf(5,2,1,0,5,0,0,1,0,0,0,0,0,0)), output)
        assertArrayEquals(
            byteArrayOf(5,1,2,1,1,97,1,98,5,1,0,3,14) + "origin.invalid".toByteArray() + byteArrayOf(0,80),
            output.toByteArray(),
        )
        assertThrows(DownloadProxyFailure::class.java) {
            DownloadProxyHandshake.socks5(config, "origin.invalid", 80, ByteArrayInputStream(byteArrayOf(5,0)), ByteArrayOutputStream())
        }
    }

    @Test fun nonHttpProxiesNeverGenerateAnHttpProxyAuthorizationHeader() {
        val config = DownloadProxyPolicy.parse("localhost", "1080", "a", "b", DownloadProxyProtocol.SOCKS5)
        assertNull(DownloadProxyPolicy.connectAuthorization(config, config.proxy, 407, "CONNECT", true, false))
    }
}

class ExpandedProxyLoopbackTest {
    // Providers other suites (Robolectric/Conscrypt, BouncyCastle via
    // HeldCertificate) register in this shared test JVM. If SunJSSE's
    // SignatureScheme initializes while they are present, its <clinit> can
    // fail permanently for the whole JVM (NoClassDefFoundError:
    // SSLSessionImpl). This plain-JVM fixture must run with only the JDK
    // providers, then restore whatever was removed for later suites.
    private val removedProviders = mutableListOf<Pair<Int, java.security.Provider>>()

    private fun isolateJdkProviders() {
        val jdkProviders = setOf(
            "SUN", "SunRsaSign", "SunEC", "SunJSSE", "SunJCE", "SunJGSS",
            "SunSASL", "XMLDSig", "SunPCSC", "JdkLDAP", "JdkSASL",
            "SunPKCS11", "SunMSCAPI", "Apple",
        )
        java.security.Security.getProviders().forEachIndexed { index, provider ->
            if (provider.name !in jdkProviders &&
                removedProviders.none { it.second.name == provider.name }
            ) {
                removedProviders += index to provider
            }
        }
        removedProviders.forEach { java.security.Security.removeProvider(it.second.name) }
    }

    @After fun restoreProviders() {
        removedProviders.sortedBy { it.first }.forEach { (index, provider) ->
            if (java.security.Security.getProvider(provider.name) == null) {
                java.security.Security.insertProviderAt(provider, index + 1)
            }
        }
        removedProviders.clear()
    }

    @Test fun socks5UsesProxyDnsAndRoutesActualHttpWithoutDirectRetry() {
        java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 5_000
            val workers = java.util.concurrent.Executors.newSingleThreadExecutor()
            try {
                val observed = workers.submit<String> {
                    listener.accept().use { peer ->
                        peer.soTimeout = 5_000
                        val input = java.io.DataInputStream(peer.getInputStream())
                        val out = peer.getOutputStream()
                        assertEquals(5, input.readUnsignedByte())
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(0, input.readUnsignedByte())
                        out.write(byteArrayOf(5,0)); out.flush()
                        assertEquals(5, input.readUnsignedByte())
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(0, input.readUnsignedByte())
                        assertEquals(3, input.readUnsignedByte())
                        val address = ByteArray(input.readUnsignedByte())
                        input.readFully(address)
                        assertEquals("origin.invalid", String(address, Charsets.US_ASCII))
                        assertEquals(80, input.readUnsignedShort())
                        out.write(byteArrayOf(5,0,0,1,0,0,0,0,0,0)); out.flush()
                        val request = input.readFixtureHeaders()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                        out.flush()
                        request
                    }
                }
                val cfg = DownloadProxyPolicy.parse("127.0.0.1", listener.localPort.toString(), "", "", DownloadProxyProtocol.SOCKS5)
                val uri = java.net.URL("http://origin.invalid/test")
                DownloadTransferProxy(cfg).use { proxy ->
                    val client = proxy.configure(okhttp3.OkHttpClient.Builder(), uri).build()
                    client.newCall(okhttp3.Request.Builder().url(uri).build()).execute().use {
                        assertEquals(200, it.code)
                        assertEquals("ok", it.body?.string())
                    }
                }
                assertTrue(observed.get(5, java.util.concurrent.TimeUnit.SECONDS).startsWith("GET /test HTTP/1.1"))
            } finally {
                workers.shutdownNow()
            }
        }
    }

    @Test fun httpsOriginKeepsItsOwnTlsInsideValidatedProxyTls() {
        isolateJdkProviders()
        val proxyCert = okhttp3.tls.HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
        val originCert = okhttp3.tls.HeldCertificate.Builder().addSubjectAlternativeName("origin.invalid").build()
        // HeldCertificate may register BouncyCastle; isolate again before
        // any SunJSSE socket is created.
        isolateJdkProviders()
        // Robolectric can change the default provider for the whole JVM. This
        // plain-JVM socket fixture uses the same JSSE provider on both sides.
        fun fixtureTls(keys: Array<javax.net.ssl.KeyManager>?, trust: Array<javax.net.ssl.TrustManager>?) =
            javax.net.ssl.SSLContext.getInstance("TLS", "SunJSSE").apply { init(keys, trust, null) }

        fun fixtureStore() = java.security.KeyStore.getInstance("PKCS12", "SUN").apply { load(null, null) }

        fun trust(cert: okhttp3.tls.HeldCertificate): javax.net.ssl.X509TrustManager {
            val store = fixtureStore().apply { setCertificateEntry("peer", cert.certificate) }
            return javax.net.ssl.TrustManagerFactory.getInstance("PKIX", "SunJSSE").run {
                init(store)
                trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().single()
            }
        }

        fun server(cert: okhttp3.tls.HeldCertificate): java.net.ServerSocket {
            val password = "test fixture".toCharArray()
            val store = fixtureStore().apply {
                setKeyEntry("identity", cert.keyPair.private, password, arrayOf(cert.certificate))
            }
            val factory = javax.net.ssl.KeyManagerFactory.getInstance("SunX509", "SunJSSE").apply {
                init(store, password)
            }
            return fixtureTls(factory.keyManagers, null).serverSocketFactory
                .createServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
                .also { it.soTimeout = 10_000 }
        }

        val proxyTrust = trust(proxyCert)
        val originTrust = trust(originCert)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            server(proxyCert).use { proxyServer ->
                server(originCert).use { originServer ->
                    val origin = workers.submit<String> {
                        originServer.accept().use { peer ->
                            peer.soTimeout = 10_000
                            (peer as javax.net.ssl.SSLSocket).startHandshake()
                            val headers = peer.getInputStream().readFixtureHeaders()
                            peer.getOutputStream().apply {
                                write("HTTP/1.1 200 OK\r\nContent-Length: 6\r\nConnection: close\r\n\r\norigin".toByteArray())
                                flush()
                            }
                            headers
                        }
                    }
                    val tunnel = workers.submit<String> {
                        proxyServer.accept().use { peer ->
                            peer.soTimeout = 10_000
                            (peer as javax.net.ssl.SSLSocket).startHandshake()
                            val connect = peer.getInputStream().readFixtureHeaders()
                            peer.getOutputStream().apply {
                                write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                                flush()
                            }
                            java.net.Socket("127.0.0.1", originServer.localPort).use { upstream ->
                                upstream.soTimeout = 10_000
                                val relay = workers.submit {
                                    runCatching { peer.getInputStream().copyTo(upstream.getOutputStream()) }
                                }
                                upstream.getInputStream().copyTo(peer.getOutputStream())
                                peer.getOutputStream().flush()
                                relay.cancel(true)
                            }
                            connect
                        }
                    }
                    val config = DownloadProxyPolicy.parse("127.0.0.1", proxyServer.localPort.toString(), "", "", DownloadProxyProtocol.HTTPS)
                    val url = java.net.URL("https://origin.invalid/test")
                    try {
                        DownloadTransferProxy(config, fixtureTls(null, arrayOf(proxyTrust)).socketFactory).use { proxy ->
                            val client = proxy.configure(okhttp3.OkHttpClient.Builder()
                                .sslSocketFactory(fixtureTls(null, arrayOf(originTrust)).socketFactory, originTrust)
                                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                                .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS), url).build()
                            val request = okhttp3.Request.Builder().url(url).header("Authorization","Bearer origin-only").build()
                            client.newCall(request).execute().use {
                                assertEquals(200, it.code)
                                assertEquals("origin", it.body?.string())
                            }
                        }
                    } catch (failure: Exception) {
                        // If a peer closed first, expose its error rather than just
                        // reporting the client's EOF from a partially read tunnel.
                        for (worker in listOf(tunnel, origin)) {
                            try {
                                worker.get(1, java.util.concurrent.TimeUnit.SECONDS)
                            } catch (serverError: java.util.concurrent.ExecutionException) {
                                failure.addSuppressed(serverError.cause ?: serverError)
                            } catch (_: java.util.concurrent.TimeoutException) {
                                // The connection may have failed before this worker ran.
                            }
                        }
                        throw failure
                    }
                    val observedConnect = tunnel.get(5, java.util.concurrent.TimeUnit.SECONDS)
                    assertTrue(observedConnect.startsWith("CONNECT origin.invalid:443 HTTP/1.1"))
                    assertFalse(observedConnect.contains("origin-only"))
                    assertTrue(origin.get(5, java.util.concurrent.TimeUnit.SECONDS).contains("Authorization: Bearer origin-only"))
                }
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private fun java.io.InputStream.readFixtureHeaders(): String = buildString {
        repeat(8192) {
            val byte = read()
            if (byte < 0) error("Cabeçalhos incompletos")
            append(byte.toChar())
            if (endsWith("\r\n\r\n")) return@buildString
        }
        error("Cabeçalhos longos")
    }
}
