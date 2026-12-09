package com.reivex.browser.proxy

import okhttp3.Credentials
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * OkHttp needs a route address even when the proxy resolves the origin. This
 * sentinel never becomes a connect destination: every socket below rejects
 * any other route and connects exclusively to the configured proxy endpoint.
 */
internal val DOWNLOAD_PROXY_ROUTE_SENTINEL = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

internal class DownloadProxyTunnelFactory(
    private val config: DownloadProxyConfig,
    private val originHost: String,
    private val originPort: Int,
    private val tlsFactory: SSLSocketFactory?,
) : SocketFactory() {
    override fun createSocket(): Socket = ProxyTunnelSocket(config, originHost, originPort, tlsFactory)
    override fun createSocket(host: String?, port: Int): Socket = unsupported()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = unsupported()
    override fun createSocket(host: InetAddress?, port: Int): Socket = unsupported()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = unsupported()
    private fun unsupported(): Nothing = throw DownloadProxyFailure(true, "Rota de proxy incompatível com este cliente.")
}

private class ProxyTunnelSocket(
    private val config: DownloadProxyConfig,
    private val originHost: String,
    private val originPort: Int,
    private val tlsFactory: SSLSocketFactory?,
) : Socket() {
    @Volatile private var transport: Socket? = null
    @Volatile private var closed = false
    @Volatile private var established = false
    private var readTimeout = 25_000
    private var tcpNoDelay = false

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val route = endpoint as? InetSocketAddress
        // OkHttp bypasses the custom DNS callback for IP literals. It may
        // give us that address as a token; it still never becomes a target.
        val literal = originHost.takeIf { ':' in it || it.matches(Regex("(?:[0-9]+[.]){3}[0-9]+")) }
            ?.let { InetAddress.getByName(it) }
        if (route?.port != originPort || route.address == null ||
            (route.address != DOWNLOAD_PROXY_ROUTE_SENTINEL && route.address != literal) || closed || established
        ) throw DownloadProxyFailure(true, "A rota solicitada não corresponde ao proxy configurado.")
        // Validate locally without DNS. Host is the parsed HTTP authority, not a header.
        require(originHost.length in 1..253 && originHost.all { it.isLetterOrDigit() || it in ".-:" })
        try {
            val boundTimeout = timeout.coerceIn(1000, 30_000)
            when (config.protocol) {
                DownloadProxyProtocol.SOCKS4 -> openTcp(boundTimeout).let {
                    DownloadProxyHandshake.socks4(config, originHost, originPort, it.getInputStream(), it.getOutputStream())
                }
                DownloadProxyProtocol.SOCKS5 -> openTcp(boundTimeout).let {
                    DownloadProxyHandshake.socks5(config, originHost, originPort, it.getInputStream(), it.getOutputStream())
                }
                DownloadProxyProtocol.HTTPS -> openTlsTunnel(boundTimeout)
                DownloadProxyProtocol.HTTP -> throw DownloadProxyFailure(true, "Tipo de proxy inválido para esta rota.")
            }
            if (closed) throw SocketException("Conexão fechada.")
            established = true
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override fun connect(endpoint: SocketAddress?) = connect(endpoint, 20_000)

    private fun openTcp(timeout: Int): Socket {
        val socket = Socket(Proxy.NO_PROXY)
        transport = socket
        if (closed) {
            socket.close()
            throw SocketException("Conexão fechada.")
        }
        socket.soTimeout = readTimeout
        socket.tcpNoDelay = tcpNoDelay
        val endpoint = InetSocketAddress(config.host, config.port)
        if (endpoint.isUnresolved) throw UnknownHostException("Endereço do proxy indisponível.")
        socket.connect(endpoint, timeout)
        return socket
    }

    private fun tls(timeout: Int): SSLSocket {
        val tcp = openTcp(timeout)
        val factory = tlsFactory ?: SSLSocketFactory.getDefault() as SSLSocketFactory
        val socket = factory.createSocket(tcp, config.host, config.port, true) as SSLSocket
        transport = socket
        if (closed) {
            socket.close()
            throw SocketException("Conexão fechada.")
        }
        socket.soTimeout = readTimeout
        socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        socket.startHandshake()
        return socket
    }

    private fun openTlsTunnel(timeout: Int) {
        var socket = tls(timeout)
        val first = requestConnect(socket)
        if (first.code in 200..299) return
        if (first.code != 407) throw DownloadProxyHandshake.refused()
        if (!first.basic || !config.authenticated) throw DownloadProxyHandshake.authRefused()
        socket.close()
        socket = tls(timeout)
        val authenticated = requestConnect(socket, Credentials.basic(config.username, config.password, Charsets.US_ASCII))
        if (authenticated.code == 407) throw DownloadProxyHandshake.authRefused()
        if (authenticated.code !in 200..299) throw DownloadProxyHandshake.refused()
    }

    private data class ConnectReply(val code: Int, val basic: Boolean)

    private fun requestConnect(socket: Socket, auth: String? = null): ConnectReply {
        val normalized = if (':' in originHost) "[$originHost]" else originHost
        val target = "$normalized:$originPort"
        val request = buildString {
            append("CONNECT $target HTTP/1.1\r\nHost: $target\r\n")
            if (auth != null) append("Proxy-Authorization: $auth\r\n")
            append("\r\n")
        }
        socket.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
        val input = socket.getInputStream()
        val status = Regex("^HTTP/1\\.[01] ([1-5][0-9]{2})( .*|)$")
            .matchEntire(input.proxyLine())?.groupValues?.get(1)?.toIntOrNull() ?: throw DownloadProxyHandshake.refused()
        var basic = false
        var size = 0
        repeat(40) {
            val row = input.proxyLine()
            size += row.length + 2
            if (size > 8192) throw DownloadProxyHandshake.refused()
            if (row.isEmpty()) return ConnectReply(status, basic)
            if (row.substringBefore(':').equals("Proxy-Authenticate", true) &&
                row.substringAfter(':').trim().takeWhile { !it.isWhitespace() }.equals("Basic", true)
            ) basic = true
        }
        throw DownloadProxyHandshake.refused()
    }

    /** Do not buffer past CONNECT headers into the origin's TLS stream. */
    private fun InputStream.proxyLine(): String {
        val line = StringBuilder()
        repeat(1024) {
            val next = read()
            if (next < 0) throw EOFException("O proxy encerrou a conexão.")
            if (next == 13) {
                if (read() != 10) throw DownloadProxyHandshake.refused()
                return line.toString()
            }
            if (next !in 32..126 && next != 9) throw DownloadProxyHandshake.refused()
            line.append(next.toChar())
        }
        throw DownloadProxyHandshake.refused()
    }

    override fun close() { closed = true; established = false; transport?.close() }
    override fun isConnected(): Boolean = established
    override fun isBound(): Boolean = transport?.isBound == true
    override fun isClosed(): Boolean = closed
    override fun isInputShutdown() = transport?.isInputShutdown == true
    override fun isOutputShutdown() = transport?.isOutputShutdown == true
    override fun getInputStream(): InputStream = socket().getInputStream()
    override fun getOutputStream(): OutputStream = socket().getOutputStream()
    override fun getSoTimeout(): Int = readTimeout
    override fun setSoTimeout(timeout: Int) { readTimeout = timeout; transport?.soTimeout = timeout }
    override fun setTcpNoDelay(on: Boolean) { tcpNoDelay = on; transport?.tcpNoDelay = on }
    override fun getTcpNoDelay() = tcpNoDelay
    override fun getInetAddress(): InetAddress = DOWNLOAD_PROXY_ROUTE_SENTINEL
    override fun getPort(): Int = originPort
    override fun getRemoteSocketAddress(): SocketAddress? =
        if (established) InetSocketAddress(DOWNLOAD_PROXY_ROUTE_SENTINEL, originPort) else null
    override fun getLocalAddress(): InetAddress? = transport?.localAddress
    override fun getLocalPort(): Int = transport?.localPort ?: -1
    override fun getLocalSocketAddress(): SocketAddress? = transport?.localSocketAddress
    override fun shutdownInput() = socket().shutdownInput()
    override fun shutdownOutput() = socket().shutdownOutput()
    private fun socket(): Socket = transport?.takeIf { established && !closed } ?: throw SocketException("Proxy ainda não conectado.")
}
