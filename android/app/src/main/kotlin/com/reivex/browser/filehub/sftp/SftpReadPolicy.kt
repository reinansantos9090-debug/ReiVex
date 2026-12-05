package com.reivex.browser.filehub.sftp

import java.net.IDN
import java.security.MessageDigest
import java.util.Locale
import kotlin.io.encoding.Base64

internal enum class SftpFailure {
    INVALID_SETTINGS, KEY_MISMATCH, CONNECT, SIGN_IN, PATH, CHANGED, TRANSFER, STORAGE, TIMEOUT,
}

internal class SftpReadException(val reason: SftpFailure) : Exception()

internal enum class SftpHostKeyType(val algorithms: String) {
    ECDSA("ecdsa-sha2-nistp256"),
    RSA("rsa-sha2-512,rsa-sha2-256"),
}

internal class SftpEndpoint private constructor(
    val host: String,
    val port: Int,
    val keyType: SftpHostKeyType,
    private val expectedFingerprint: String,
) {
    val pinScope: String get() = "[$host]:$port"

    fun matches(scope: String, key: ByteArray): Boolean {
        if (scope != pinScope) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val actual = Base64.Default.encode(digest).trimEnd('=')
        return MessageDigest.isEqual(
            expectedFingerprint.toByteArray(Charsets.US_ASCII),
            actual.toByteArray(Charsets.US_ASCII),
        )
    }

    companion object {
        fun parse(
            host: String,
            port: String,
            fingerprint: String,
            keyType: SftpHostKeyType = SftpHostKeyType.ECDSA,
        ): SftpEndpoint? {
            val address = host.trim()
            val ascii = if (address.contains(':')) {
                // Brackets are optional for an IPv6 address; a zone identifier is not a host.
                address.removeSurrounding("[", "]").lowercase(Locale.ROOT).takeIf {
                    it.matches(Regex("[0-9a-f:.]{2,45}")) && it.count { c -> c == ':' } >= 2
                }
            } else {
                runCatching { IDN.toASCII(address, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
                    ?.lowercase(Locale.ROOT)?.takeIf { it.length in 1..253 && it != "." }
            } ?: return null
            val portNumber = port.trim().takeIf { it.matches(Regex("[0-9]{1,5}")) }
                ?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val expected = fingerprint.trim().removePrefix("SHA256:").removeSuffix("=")
            if (!expected.matches(Regex("[A-Za-z0-9+/]{43}"))) return null
            val decoded = runCatching { Base64.Default.decode("$expected=") }.getOrNull() ?: return null
            // Require the canonical encoding, including unused low bits of the final character.
            if (decoded.size != 32 || Base64.Default.encode(decoded).trimEnd('=') != expected) return null
            return SftpEndpoint(ascii, portNumber, keyType, expected)
        }
    }
}

@ConsistentCopyVisibility
internal data class SftpPath private constructor(val parts: List<String>) {
    val absolute: String get() = parts.joinToString("/", "/")

    fun contains(path: SftpPath): Boolean =
        parts.size <= path.parts.size && parts.indices.all { parts[it] == path.parts[it] }

    fun parentWithin(root: SftpPath): SftpPath? =
        if (root.contains(this) && parts.size > root.parts.size) SftpPath(parts.dropLast(1)) else null

    fun child(name: String): SftpPath? =
        if (validName(name)) parse(absolute.trimEnd('/') + "/" + name) else null

    fun prefixes(): List<SftpPath> =
        (1..parts.size).map { SftpPath(parts.take(it)) }.ifEmpty { listOf(this) }

    companion object {
        fun parse(value: String): SftpPath? {
            if (!value.startsWith('/') || value.toByteArray(Charsets.UTF_8).size > 4096) return null
            if (value == "/") return SftpPath(emptyList())
            val parts = value.removePrefix("/").removeSuffix("/").split('/')
            return if (parts.size <= 32 && parts.all(::validName)) SftpPath(parts) else null
        }

        fun validName(value: String): Boolean =
            value.isNotEmpty() && value != "." && value != ".." && '\uFFFD' !in value &&
                value.toByteArray(Charsets.UTF_8).let { it.size <= 255 && it.toString(Charsets.UTF_8) == value } &&
                value.none {
                    // JSch treats \\, * and ? specially. We reject ambiguous paths instead of globbing.
                    it == '/' || it == '\\' || it == '*' || it == '?' || it.isISOControl() ||
                        it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
                }
    }
}

internal data class SftpEntry(
    val path: SftpPath,
    val isDirectory: Boolean,
    val size: Long?,
    val modified: Int?,
) {
    val name: String get() = path.parts.last()
}

internal data class SftpListing(val entries: List<SftpEntry>, val truncated: Boolean)
