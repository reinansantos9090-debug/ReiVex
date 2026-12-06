package com.reivex.browser.filehub.sftp

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

/** Ceiling for private staging; zero-byte files use the immediate SFTP tool. */
internal const val SFTP_QUEUE_MAX_FILE_BYTES = 256L * 1024 * 1024

/**
 * A snapshot of a regular file from a caller-reviewed, pinned session. The caller owns review
 * and consent; neither this snapshot nor its decoded form authenticates a session. Size and mtime
 * are revalidation hints only, not stable validators for resuming a partial download.
 */
internal class SftpQueuedSource private constructor(
    val endpoint: SftpEndpoint,
    private val rootPath: String,
    private val reviewedPath: String,
    private val reviewedSize: Long,
    private val reviewedModified: Int,
    val credentialScope: UUID,
) {
    val root: SftpPath get() = checkNotNull(SftpPath.parse(rootPath))
    val reviewed: SftpEntry get() = SftpEntry(
        checkNotNull(SftpPath.parse(reviewedPath)), false, reviewedSize, reviewedModified,
    )

    /** Deduplicate a reviewed snapshot within one random, caller-owned credential scope. */
    fun queueSignature(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun field(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
            digest.update(bytes)
        }
        field("reivex:pinned-sftp:queue:v1")
        field(endpoint.host)
        field(endpoint.port.toString())
        field(endpoint.keyType.name)
        field(endpoint.fingerprintSha256)
        field(rootPath)
        field(reviewedPath)
        field(reviewedSize.toString())
        field(reviewedModified.toString())
        field(credentialScope.toString())
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun toString(): String = "SftpQueuedSource([redacted])"

    companion object {
        fun review(
            endpoint: SftpEndpoint,
            root: SftpPath,
            reviewed: SftpEntry,
            credentialScope: UUID,
        ): SftpQueuedSource? {
            if (reviewed.isDirectory || reviewed.size == null ||
                reviewed.size !in 1L..SFTP_QUEUE_MAX_FILE_BYTES || reviewed.modified == null ||
                credentialScope.version() != 4 || credentialScope.variant() != 2
            ) return null
            val rootSnapshot = SftpPath.parse(root.absolute) ?: return null
            val pathSnapshot = SftpPath.parse(reviewed.path.absolute) ?: return null
            if (pathSnapshot.parts.size <= rootSnapshot.parts.size || !rootSnapshot.contains(pathSnapshot) ||
                pathSnapshot.parts.last().length > 200
            ) return null
            return SftpQueuedSource(endpoint, rootSnapshot.absolute, pathSnapshot.absolute,
                reviewed.size, reviewed.modified, credentialScope)
        }
    }
}

/** Serialized text belongs only inside the authenticated, row-bound storage envelope. */
internal class SftpQueuedSecret private constructor(
    val source: SftpQueuedSource,
    val username: String,
    private val password: String,
) {
    /** The caller owns the copy and must wipe it, including when opening a session fails. */
    fun passwordBytes(): ByteArray = password.toByteArray(Charsets.UTF_8)

    fun encryptForStorage(encrypt: (String) -> String): String {
        val endpoint = source.endpoint
        val entry = source.reviewed
        val payload = JSONObject()
            .put("type", TYPE)
            .put("version", VERSION)
            .put("host", endpoint.host)
            .put("port", endpoint.port)
            .put("keyType", endpoint.keyType.name)
            .put("pinSha256", endpoint.fingerprintSha256)
            .put("root", source.root.absolute)
            .put("path", entry.path.absolute)
            .put("size", requireNotNull(entry.size))
            .put("modified", requireNotNull(entry.modified))
            .put("credentialScope", source.credentialScope.toString())
            .put("username", username)
            .put("password", password)
        return encrypt(payload.toString())
    }

    override fun toString(): String = "SftpQueuedSecret([redacted])"

    companion object {
        private const val TYPE = "pinned-sftp"
        private const val VERSION = 1
        private const val USER_BYTES = 256
        private const val PASSWORD_BYTES = 1024
        private val payloadKeys = setOf(
            "type", "version", "host", "port", "keyType", "pinSha256", "root", "path", "size", "modified",
            "credentialScope", "username", "password",
        )

        fun create(source: SftpQueuedSource, username: String, password: String): SftpQueuedSecret? {
            if (username.isBlank() || username.any(Char::isISOControl) || !boundedUtf8(username, USER_BYTES) ||
                password.isEmpty() || !boundedUtf8(password, PASSWORD_BYTES)
            ) return null
            return SftpQueuedSecret(source, username, password)
        }

        fun decode(payload: JSONObject): SftpQueuedSecret? {
            if (payload.length() != payloadKeys.size || payloadKeys.any { !payload.has(it) } ||
                payload.text("type", TYPE.length) != TYPE || payload.integer("version") != VERSION.toLong()
            ) return null
            val host = payload.text("host", 253) ?: return null
            val port = payload.integer("port")?.takeIf { it in 1L..65_535L } ?: return null
            val keyTypeName = payload.text("keyType", 16) ?: return null
            val keyType = SftpHostKeyType.entries.firstOrNull { it.name == keyTypeName } ?: return null
            val pin = payload.text("pinSha256", 43)?.takeIf { it.length == 43 } ?: return null
            val endpoint = SftpEndpoint.parse(host, port.toString(), pin, keyType)
                ?.takeIf { it.host == host && it.fingerprintSha256 == pin } ?: return null
            val root = payload.canonicalPath("root") ?: return null
            val path = payload.canonicalPath("path") ?: return null
            val size = payload.integer("size") ?: return null
            // JSch preserves the signed Int bit pattern of SFTP v3's unsigned seconds.
            val modified = payload.integer("modified")
                ?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt() ?: return null
            val scopeText = payload.text("credentialScope", 36)?.takeIf { it.length == 36 } ?: return null
            val scope = runCatching { UUID.fromString(scopeText) }.getOrNull()
                ?.takeIf { it.toString() == scopeText } ?: return null
            val source = SftpQueuedSource.review(endpoint, root, SftpEntry(path, false, size, modified), scope)
                ?: return null
            return create(source, payload.text("username", USER_BYTES) ?: return null,
                payload.text("password", PASSWORD_BYTES) ?: return null)
        }

        private fun boundedUtf8(value: String, limit: Int): Boolean =
            value.length <= limit && Charsets.UTF_8.newEncoder().canEncode(value) &&
                value.toByteArray(Charsets.UTF_8).size <= limit

        private fun JSONObject.text(key: String, limit: Int): String? =
            (opt(key) as? String)?.takeIf { it.length <= limit }

        private fun JSONObject.canonicalPath(key: String): SftpPath? {
            val value = text(key, 4096) ?: return null
            return SftpPath.parse(value)?.takeIf { it.absolute == value }
        }

        private fun JSONObject.integer(key: String): Long? = when (val value = opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
    }
}
