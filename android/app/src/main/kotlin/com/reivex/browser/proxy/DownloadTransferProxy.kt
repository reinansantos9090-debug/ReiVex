package com.reivex.browser.proxy

import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Proxy
import java.net.InetAddress
import java.net.UnknownHostException
import java.net.URL
import javax.net.ssl.SSLSocketFactory

/** One immutable proxy route per attempt, including redirects and concurrent ranges. */
internal class DownloadTransferProxy(
    private val config: DownloadProxyConfig,
    private val tlsFactory: SSLSocketFactory? = null,
) : AutoCloseable {
    private val pool = ConnectionPool()
    private val tunnelClients = LinkedHashMap<Pair<String, Int>, Tunnel>()

    private class Tunnel(config: DownloadProxyConfig, host: String, port: Int, tlsFactory: SSLSocketFactory?) {
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (!hostname.equals(host, true)) throw UnknownHostException("Destino fora da rota do proxy.")
                return listOf(DOWNLOAD_PROXY_ROUTE_SENTINEL)
            }
        }
        val sockets = DownloadProxyTunnelFactory(config, host, port, tlsFactory)
    }

    private fun tunnel(host: String, port: Int): Tunnel = synchronized(tunnelClients) {
        val key = host to port
        tunnelClients[key] ?: Tunnel(config, host, port, tlsFactory).also { created ->
            if (tunnelClients.size >= 16) tunnelClients.remove(tunnelClients.keys.first())
            tunnelClients[key] = created
        }
    }

    private val httpAuth = Authenticator { route, response ->
        val request = response.request
        val challenges = response.challenges()
        // OkHttp synthetic CONNECT preflight is not an actual proxy challenge.
        if (challenges.any { it.scheme.equals("OkHttp-Preemptive", true) }) return@Authenticator null
        val header = DownloadProxyPolicy.connectAuthorization(
            config, route?.proxy, response.code, request.method,
            challenges.any { it.scheme.equals("basic", true) },
            request.header("Proxy-Authorization") != null,
        ) ?: throw DownloadProxyHandshake.authRefused()
        request.newBuilder().header("Proxy-Authorization", header).build()
    }

    fun configure(builder: OkHttpClient.Builder, url: URL): OkHttpClient.Builder {
        if (!DownloadProxyPolicy.canSendRequest(config, url)) {
            throw DownloadProxyFailure(true, "Proxy com usuário e senha exige download HTTPS. Use um link HTTPS ou altere o proxy nas configurações.")
        }
        builder.connectionPool(pool).authenticator(Authenticator.NONE)
        if (config.protocol == DownloadProxyProtocol.HTTP) return builder.proxy(config.proxy).proxyAuthenticator(httpAuth)
        val host = url.host.removeSurrounding("[", "]")
        val port = if (url.port > 0) url.port else url.defaultPort
        val route = tunnel(host, port)
        return builder
            .proxy(Proxy.NO_PROXY) // The explicit tunnel factory owns all TCP.
            .proxyAuthenticator(Authenticator.NONE)
            .dns(route.dns)
            .socketFactory(route.sockets)
    }

    override fun close() {
        synchronized(tunnelClients) { tunnelClients.clear() }
        pool.evictAll()
    }
}
