package com.reivex.browser.proxy

import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.net.URL

/** One immutable proxy route per attempt, including redirects and concurrent ranges. */
internal class DownloadTransferProxy(private val config: DownloadProxyConfig) : AutoCloseable {
    private val pool = ConnectionPool()

    fun configure(builder: OkHttpClient.Builder, url: URL): OkHttpClient.Builder {
        if (!DownloadProxyPolicy.canSendRequest(config, url)) {
            throw DownloadProxyFailure(true, "Proxy com usuário e senha exige download HTTPS. Use um link HTTPS ou altere o proxy nas configurações.")
        }
        return builder
            .proxy(config.proxy)
            .connectionPool(pool)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator { route, response ->
                val request = response.request
                val challenges = response.challenges()
                // OkHttp uses this synthetic challenge to offer optional preemptive auth.
                // Wait for the real proxy response rather than sending the secret blindly.
                if (challenges.any { it.scheme.equals("OkHttp-Preemptive", true) }) return@proxyAuthenticator null
                val header = DownloadProxyPolicy.connectAuthorization(
                    config, route?.proxy, response.code, request.method,
                    challenges.any { it.scheme.equals("basic", true) },
                    request.header("Proxy-Authorization") != null,
                )
                if (header == null) throw DownloadProxyFailure(
                    true, "O proxy recusou a autenticação. Confira as credenciais e o tipo de autenticação nas configurações.",
                )
                request.newBuilder().header("Proxy-Authorization", header).build()
            }
    }

    override fun close() = pool.evictAll()
}
