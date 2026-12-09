package com.reivex.browser.proxy

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import okhttp3.Credentials
import java.util.Locale

internal enum class DownloadProxyProtocol(val label: String) {
    HTTP("HTTP"), HTTPS("HTTPS (TLS ao proxy)"), SOCKS4("SOCKS4/4a"), SOCKS5("SOCKS5"),
}

internal class DownloadProxyConfig(
    val host: String, val port: Int, val username: String, val password: String,
    val protocol: DownloadProxyProtocol = DownloadProxyProtocol.HTTP,
) {
    val authenticated get() = username.isNotEmpty()
    val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
    override fun toString() = "DownloadProxyConfig(configured)"
}

internal class DownloadProxyFailure(val permanent: Boolean, message: String) : IOException(message)

internal object DownloadProxyPolicy {
    private const val BAD_ADDRESS = "Informe só o nome ou IP do proxy, sem endereço de página."
    private const val BAD_PORT = "Informe uma porta entre 1 e 65535."
    private const val BAD_AUTH = "Informe usuário e senha válidos; o usuário não pode conter dois-pontos."

    fun parse(
        rawHost: String, rawPort: String, username: String, password: String,
        protocol: DownloadProxyProtocol = DownloadProxyProtocol.HTTP,
    ): DownloadProxyConfig {
        val value = rawHost.trim()
        require(value.length in 1..253 && value.none { it.isWhitespace() || it.code !in 33..126 || it in "/?#@%\\" }) { BAD_ADDRESS }
        val authority = when {
            value.startsWith("[") && value.endsWith("]") -> value
            value.count { it == ':' } >= 2 && '[' !in value && ']' !in value -> "[$value]"
            else -> value
        }
        val uri = runCatching { URI("http://$authority/") }.getOrNull()
        require(uri?.rawAuthority == authority && uri.port == -1 &&
            uri.rawUserInfo == null && !uri.host.isNullOrBlank() &&
            (':' !in value || value.count { it == ':' } >= 2)
        ) { BAD_ADDRESS }
        val host = checkNotNull(uri.host).removeSurrounding("[", "]").lowercase(Locale.ROOT)
        val port = rawPort.trim().takeIf { it.length in 1..5 && it.all { c -> c in '0'..'9' } }
            ?.toIntOrNull()?.takeIf { it in 1..65535 }
        require(port != null) { BAD_PORT }
        require(username.length <= 128 && password.length <= (if (protocol == DownloadProxyProtocol.SOCKS5) 255 else 256) &&
            username.all { it.code in 32..126 && it != ':' } && password.all { it.code in 32..126 } &&
            (if (protocol == DownloadProxyProtocol.SOCKS4) password.isEmpty() &&
                (username.isEmpty() || username.isNotBlank()) else (username.isEmpty() && password.isEmpty() ||
                username.isNotBlank() && password.isNotEmpty()))
        ) { if (protocol == DownloadProxyProtocol.SOCKS4) "SOCKS4 não aceita senha; o identificador é opcional." else BAD_AUTH }
        return DownloadProxyConfig(host, port, username, password, protocol)
    }

    fun applies(profileBound: Boolean, webDav: Boolean, metalink: Boolean, adaptive: Boolean) =
        !profileBound && !webDav && !metalink && !adaptive

    fun canSendRequest(config: DownloadProxyConfig, url: URL) =
        config.protocol != DownloadProxyProtocol.HTTP || !config.authenticated || url.protocol.equals("https", ignoreCase = true)

    /**
     * A plain HTTP proxy can forward arbitrary request headers. Do not place
     * credentials on a file GET, even after 407. They belong to HTTPS CONNECT.
     */
    fun connectAuthorization(
        config: DownloadProxyConfig,
        routeProxy: Proxy?,
        status: Int,
        method: String,
        basicChallenge: Boolean,
        alreadyTried: Boolean,
    ): String? {
        if (config.protocol != DownloadProxyProtocol.HTTP || !config.authenticated || routeProxy != config.proxy || status != 407 ||
            method != "CONNECT" || !basicChallenge || alreadyTried) return null
        return Credentials.basic(config.username, config.password, Charsets.US_ASCII)
    }
}
