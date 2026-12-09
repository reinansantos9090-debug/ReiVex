package com.reivex.browser.proxy

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress

/** Bounded standard CONNECT exchanges. Nothing falls back to origin TCP or origin DNS. */
internal object DownloadProxyHandshake {
    fun socks4(config: DownloadProxyConfig, host: String, port: Int, input: InputStream, output: OutputStream) {
        val ipv4 = ipv4(host)
        if (ipv4 == null && host.contains(':')) {
            throw DownloadProxyFailure(true, "SOCKS4 não atende destinos IPv6. Use SOCKS5 ou outro tipo de proxy.")
        }
        output.write(byteArrayOf(4, 1))
        output.writePort(port)
        output.write(ipv4 ?: byteArrayOf(0, 0, 0, 1))
        output.write(config.username.toByteArray(Charsets.US_ASCII))
        output.write(0)
        if (ipv4 == null) {
            output.write(hostBytes(host))
            output.write(0)
        }
        output.flush()
        val version = input.required()
        val status = input.required()
        repeat(6) { input.required() }
        if (version != 0 || status != 90) throw refused()
    }

    fun socks5(config: DownloadProxyConfig, host: String, port: Int, input: InputStream, output: OutputStream) {
        val method = if (config.authenticated) 2 else 0
        output.write(byteArrayOf(5, 1, method.toByte()))
        output.flush()
        if (input.required() != 5 || input.required() != method) throw authRefused()
        if (method == 2) {
            val user = config.username.toByteArray(Charsets.US_ASCII)
            val pass = config.password.toByteArray(Charsets.US_ASCII)
            try {
                output.write(byteArrayOf(1, user.size.toByte()))
                output.write(user)
                output.write(pass.size)
                output.write(pass)
                output.flush()
                if (input.required() != 1 || input.required() != 0) throw authRefused()
            } finally {
                user.fill(0)
                pass.fill(0)
            }
        }
        output.write(byteArrayOf(5, 1, 0))
        val ipv4 = ipv4(host)
        when {
            ipv4 != null -> { output.write(1); output.write(ipv4) }
            ':' in host -> {
                // A colon commits the parser to numeric IPv6; do not resolve hostnames locally.
                val address = InetAddress.getByName(host).address
                output.write(if (address.size == 16) 4 else 1)
                output.write(address)
            }
            else -> hostBytes(host).also { output.write(3); output.write(it.size); output.write(it) }
        }
        output.writePort(port)
        output.flush()
        if (input.required() != 5 || input.required() != 0 || input.required() != 0) throw refused()
        val size = when (input.required()) {
            1 -> 4
            4 -> 16
            3 -> input.required().takeIf { it > 0 } ?: throw refused()
            else -> throw refused()
        }
        repeat(size + 2) { input.required() }
    }

    internal fun authRefused() = DownloadProxyFailure(true, "O proxy recusou o método de autenticação ou as credenciais.")
    internal fun refused() = DownloadProxyFailure(false, "A conexão pelo proxy não foi estabelecida. Nenhuma rota direta foi usada.")

    private fun hostBytes(host: String) = host.toByteArray(Charsets.US_ASCII).also {
        if (it.size !in 1..253 || host.any { char -> char.code !in 33..126 })
            throw DownloadProxyFailure(true, "O endereço do destino não é compatível com este proxy.")
    }

    private fun ipv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.length !in 1..3 || !it.all(Char::isDigit) }) return null
        val numbers = parts.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return null }
        return numbers.map(Int::toByte).toByteArray()
    }

    private fun OutputStream.writePort(port: Int) {
        write(port ushr 8)
        write(port and 255)
    }

    private fun InputStream.required(): Int = read().takeIf { it >= 0 } ?: throw EOFException("O proxy encerrou a conexão.")
}
