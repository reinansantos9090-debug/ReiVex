package com.reivex.browser.proxy

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

class DownloadProxyPolicyTest {
    @Test fun validatesProxyAddressAndCredentialsWithoutResolvingDns() {
        val config = DownloadProxyPolicy.parse(" EXAMPLE.invalid ", "8080", "cliente", "redacted")
        assertEquals("example.invalid", config.host)
        assertEquals(8080, config.port)
        assertTrue(config.proxy.address().let { (it as InetSocketAddress).isUnresolved })
        assertEquals("2001:db8::f", DownloadProxyPolicy.parse("[2001:db8::f]", "8080", "", "").host)
        assertFalse(config.toString().contains("redacted"))

        listOf("user@a.test", "https://a.test", "a.test:80", "a.test/a", "[bad]", "a.test?x=1").forEach { host ->
            assertThrows(IllegalArgumentException::class.java) { DownloadProxyPolicy.parse(host, "80", "", "") }
        }
        listOf("0", "+1", "65536", "8.0").forEach { port ->
            assertThrows(IllegalArgumentException::class.java) { DownloadProxyPolicy.parse("a.test", port, "", "") }
        }
        assertThrows(IllegalArgumentException::class.java) { DownloadProxyPolicy.parse("a.test", "80", "", "secret") }
        assertThrows(IllegalArgumentException::class.java) { DownloadProxyPolicy.parse("a.test", "80", "a:b", "secret") }
    }

    @Test fun credentialsAreForTheExpectedConnectChallengeOnly() {
        val config = DownloadProxyPolicy.parse("host.invalid", "9876", "a", "b")
        fun header(proxy: Proxy?, code: Int = 407, method: String = "CONNECT", challenge: Boolean = true, attempted: Boolean = false) =
            DownloadProxyPolicy.connectAuthorization(config, proxy, code, method, challenge, attempted)
        assertEquals("Basic YTpi", header(config.proxy))
        assertNull(header(null))
        assertNull(header(Proxy.NO_PROXY))
        assertNull(header(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("other.invalid", 9876))))
        assertNull(header(config.proxy, code = 401))
        assertNull(header(config.proxy, method = "GET"))
        assertNull(header(config.proxy, challenge = false))
        assertNull(header(config.proxy, attempted = true))
    }

    @Test fun scopeAndHttpsOnlyAuthentication() {
        assertTrue(DownloadProxyPolicy.applies(profileBound = false, webDav = false, metalink = false, adaptive = false))
        assertFalse(DownloadProxyPolicy.applies(profileBound = true, webDav = false, metalink = false, adaptive = false))
        assertFalse(DownloadProxyPolicy.applies(profileBound = false, webDav = true, metalink = false, adaptive = false))
        assertFalse(DownloadProxyPolicy.applies(profileBound = false, webDav = false, metalink = true, adaptive = false))
        assertFalse(DownloadProxyPolicy.applies(profileBound = false, webDav = false, metalink = false, adaptive = true))
        val withCredentials = DownloadProxyPolicy.parse("host.invalid", "9876", "a", "b")
        assertTrue(DownloadProxyPolicy.canSendRequest(withCredentials, URL("https://origin.invalid/")))
        assertFalse(DownloadProxyPolicy.canSendRequest(withCredentials, URL("http://origin.invalid/")))
        val without = DownloadProxyPolicy.parse("host.invalid", "9876", "", "")
        assertTrue(DownloadProxyPolicy.canSendRequest(without, URL("http://origin.invalid/")))
    }
}
