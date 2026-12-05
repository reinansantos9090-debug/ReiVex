package com.reivex.browser.credentials

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.IDN
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets.UTF_8

internal object CredentialVaultPolicy {
    private const val SECRET_MAGIC = 0x52564331
    private const val ENVELOPE_MAGIC = 0x52564531
    private const val VERSION = 1
    private const val MAX_ORIGIN_BYTES = 2048
    const val MAX_FIELD_BYTES = 16 * 1024
    const val MAX_ENVELOPE_BYTES = 64 * 1024
    private val utf8 = UTF_8

    data class Secret(val origin: String, val username: String, val password: String) {
        override fun toString(): String = "CredentialVaultSecret(redacted)"
    }
    data class Envelope(val iv: ByteArray, val ciphertext: ByteArray)

    /** Return only the canonical HTTPS origin; a path never broadens the credential scope. */
    fun normalizeHttpsOrigin(raw: String): String? {
        return try {
            if (raw.isBlank() || raw.length > MAX_FIELD_BYTES) return null
            val uri = URI(raw.trim())
            if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null) return null
            val rawHost = uri.host?.takeIf(String::isNotBlank) ?: return null
            val host = when {
                rawHost.startsWith("[") && rawHost.endsWith("]") -> rawHost.lowercase()
                rawHost.contains(':') -> "[" + rawHost.lowercase() + "]"
                else -> IDN.toASCII(rawHost.removeSuffix("."), IDN.USE_STD3_ASCII_RULES)
                    .lowercase().takeIf(String::isNotBlank) ?: return null
            }
            val port = uri.port
            if (port !in -1..65535) return null
            "https://" + host + if (port == -1 || port == 443) "" else ":$port"
        } catch (_: Exception) {
            null
        }
    }

    fun associatedData(profileId: String, normalizedOrigin: String): ByteArray {
        require(isProfileId(profileId))
        require(normalizeHttpsOrigin(normalizedOrigin) == normalizedOrigin)
        return ("ReiVex.credentials.v1\u0000" + profileId + "\u0000" + normalizedOrigin).toByteArray(utf8)
    }

    fun isProfileId(id: String): Boolean =
        id == "default" || id.matches(Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))

    fun encodeSecret(value: Secret): ByteArray {
        val username = value.username.toCharArray()
        val password = value.password.toCharArray()
        try { return encodeSecret(value.origin, username, password) }
        finally {
            username.fill('\u0000')
            password.fill('\u0000')
        }
    }

    fun encodeSecret(originValue: String, usernameChars: CharArray, passwordChars: CharArray): ByteArray {
        require(normalizeHttpsOrigin(originValue) == originValue)
        val origin = originValue.toByteArray(utf8)
        val username = encodeChars(usernameChars)
        val password = encodeChars(passwordChars)
        try {
            require(origin.size <= MAX_ORIGIN_BYTES && username.size <= MAX_FIELD_BYTES &&
                password.isNotEmpty() && password.size <= MAX_FIELD_BYTES)
            val output = ByteArrayOutputStream()
            DataOutputStream(output).use { data ->
                data.writeInt(SECRET_MAGIC)
                data.writeInt(VERSION)
                writeBytes(data, origin)
                writeBytes(data, username)
                writeBytes(data, password)
            }
            return output.toByteArray().also { require(it.size <= MAX_ENVELOPE_BYTES) }
        } finally {
            username.fill(0)
            password.fill(0)
        }
    }

    private fun encodeChars(value: CharArray): ByteArray {
        val buffer = utf8.newEncoder().encode(java.nio.CharBuffer.wrap(value))
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    fun decodeSecret(bytes: ByteArray): Secret? {
        return try {
            if (bytes.size > MAX_ENVELOPE_BYTES) return null
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readInt() != SECRET_MAGIC || input.readInt() != VERSION) return null
                val origin = readText(input, MAX_ORIGIN_BYTES) ?: return null
                val username = readText(input, MAX_FIELD_BYTES) ?: return null
                val password = readText(input, MAX_FIELD_BYTES) ?: return null
                if (input.available() != 0 || password.isEmpty()) return null
                if (normalizeHttpsOrigin(origin) != origin) return null
                Secret(origin, username, password)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Outer record contains only a version, a random 96-bit GCM IV and ciphertext/tag. */
    fun encodeEnvelope(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == 12 && ciphertext.size in 16..MAX_ENVELOPE_BYTES)
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { data ->
            data.writeInt(ENVELOPE_MAGIC)
            data.writeInt(VERSION)
            data.writeInt(iv.size)
            data.write(iv)
            data.writeInt(ciphertext.size)
            data.write(ciphertext)
        }
        return output.toByteArray()
    }

    fun decodeEnvelope(bytes: ByteArray): Envelope? {
        return try {
            if (bytes.size !in 32..(MAX_ENVELOPE_BYTES + 32)) return null
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readInt() != ENVELOPE_MAGIC || input.readInt() != VERSION) return null
                if (input.readInt() != 12) return null
                val iv = ByteArray(12).also(input::readFully)
                val length = input.readInt()
                if (length !in 16..MAX_ENVELOPE_BYTES || length != input.available()) return null
                Envelope(iv, ByteArray(length).also(input::readFully))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writeBytes(out: DataOutputStream, value: ByteArray) {
        out.writeInt(value.size)
        out.write(value)
    }

    private fun readText(input: DataInputStream, maximum: Int): String? {
        val size = input.readInt()
        if (size < 0 || size > maximum || size > input.available()) return null
        val raw = ByteArray(size).also(input::readFully)
        return utf8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw)).toString()
    }
}

/** Once claimed by the IO job, only that job can erase its arrays. */
internal class CredentialVaultPendingInput(username: CharArray, password: CharArray) {
    private var credentials: Pair<CharArray, CharArray>? = username to password

    @Synchronized fun claim(): Pair<CharArray, CharArray>? = credentials.also { credentials = null }

    fun clear() {
        claim()?.let { (username, password) ->
            username.fill('\u0000')
            password.fill('\u0000')
        }
    }
}
