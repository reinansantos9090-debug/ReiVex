package com.reivex.browser.nearby

import okhttp3.tls.HeldCertificate
import java.math.BigInteger
import java.net.Inet4Address
import java.net.Socket
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.X509KeyManager

/**
 * A per-session TLS identity for the local transfer listener.
 *
 * The key is generated in memory for one selected-network session and is never persisted. The UI
 * can export the matching public leaf certificate before starting the listener; after the session
 * ends, a new identity is generated. Clients authenticate the certificate by its SHA-256
 * fingerprint delivered through the QR and an out-of-band channel.
 */
internal class NearbyTlsIdentity private constructor(
    private val heldCertificate: HeldCertificate,
    private val sslProvider: String?,
) {
    val certificatePem: String = heldCertificate.certificatePem()
    val certificate = heldCertificate.certificate
    val fingerprint: String = certificate.encoded.sha256Hex()

    private val serverSocketFactory: SSLServerSocketFactory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val keyManager = NearbyServerKeyManager(heldCertificate)
        val context = if (sslProvider == null) SSLContext.getInstance("TLS") else SSLContext.getInstance("TLS", sslProvider)
        context.init(arrayOf<KeyManager>(keyManager), null, SecureRandom())
        context.serverSocketFactory
    }

    fun newServerSocket(): SSLServerSocket {
        val socket = serverSocketFactory.createServerSocket() as SSLServerSocket
        socket.setUseClientMode(false)
        socket.needClientAuth = false
        val enabled = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        if (enabled.isEmpty()) {
            socket.close()
            error("Este dispositivo não oferece TLS 1.2 ou mais recente.")
        }
        socket.enabledProtocols = enabled.toTypedArray()
        return socket
    }

    companion object {
        fun create(
            address: Inet4Address,
            sslProvider: String? = null,
            keyPairProvider: String? = null,
        ): NearbyTlsIdentity {
            val random = SecureRandom()
            val builder = HeldCertificate.Builder()
                .commonName("ReiVex local transfer")
                .addSubjectAlternativeName(requireNotNull(address.hostAddress))
                .serialNumber(BigInteger(159, random).add(BigInteger.ONE))
                .duration(24, TimeUnit.HOURS)
            if (keyPairProvider != null) {
                val generator = KeyPairGenerator.getInstance("EC", keyPairProvider)
                generator.initialize(ECGenParameterSpec("secp256r1"), random)
                val keyPair: KeyPair = generator.generateKeyPair()
                builder.keyPair(keyPair)
            }
            val held = builder.build()
            return NearbyTlsIdentity(held, sslProvider)
        }
    }
}

private class NearbyServerKeyManager(private val heldCertificate: HeldCertificate) : X509KeyManager {
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        if (keyType == heldCertificate.certificate.publicKey.algorithm) arrayOf(ALIAS) else null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
        if (keyType == heldCertificate.certificate.publicKey.algorithm) ALIAS else null

    override fun getCertificateChain(alias: String?): Array<java.security.cert.X509Certificate>? =
        if (alias == ALIAS) arrayOf(heldCertificate.certificate) else null

    override fun getPrivateKey(alias: String?): java.security.PrivateKey? =
        if (alias == ALIAS) heldCertificate.keyPair.private else null

    private companion object {
        const val ALIAS = "reivex-nearby"
    }
}

private fun ByteArray.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(this)
    val alphabet = "0123456789abcdef"
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            append(alphabet[value ushr 4])
            append(alphabet[value and 0x0f])
        }
    }
}
