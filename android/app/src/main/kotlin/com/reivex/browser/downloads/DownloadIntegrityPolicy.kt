package com.reivex.browser.downloads

import java.io.InputStream
import java.security.MessageDigest

internal const val DOWNLOAD_INTEGRITY_SHA256_LENGTH = 64
private const val HASH_BUFFER_BYTES = 64 * 1024
private const val SHA256_HEX = "0123456789abcdef"

internal fun normalizeExpectedSha256(text: String): String? {
    val value = text.trim()
    return value.takeIf {
        it.length == DOWNLOAD_INTEGRITY_SHA256_LENGTH && it.all { c ->
            c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        }
    }?.lowercase()
}

internal enum class DownloadIntegrityMatch {
    NO_EXPECTED_HASH, INVALID_EXPECTED_HASH, MATCH, MISMATCH,
}

internal fun compareDownloadSha256(calculated: String, expected: String): DownloadIntegrityMatch {
    if (expected.isBlank()) return DownloadIntegrityMatch.NO_EXPECTED_HASH
    val supplied = normalizeExpectedSha256(expected) ?: return DownloadIntegrityMatch.INVALID_EXPECTED_HASH
    return if (MessageDigest.isEqual(calculated.lowercase().toByteArray(Charsets.US_ASCII),
            supplied.toByteArray(Charsets.US_ASCII))) DownloadIntegrityMatch.MATCH else DownloadIntegrityMatch.MISMATCH
}

internal fun canonicalDownloadHashAlgorithm(algorithm: String): String? = when (algorithm.uppercase().replace("-", "")) {
    "SHA512" -> "SHA-512"
    "SHA256" -> "SHA-256"
    "SHA1" -> "SHA-1"
    "MD5" -> "MD5"
    else -> null
}

internal fun normalizeExpectedDownloadDigest(text: String, algorithm: String): String? {
    val canonical = canonicalDownloadHashAlgorithm(algorithm) ?: return null
    val expectedLength = when (canonical) { "SHA-512" -> 128; "SHA-256" -> 64; "SHA-1" -> 40; else -> 32 }
    val value = text.trim()
    return value.takeIf { it.length == expectedLength && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
        ?.lowercase()
}

internal val downloadReferenceHashChoices = listOf("SHA-256", "SHA-512", "SHA-1", "MD5")
internal fun strongMetalinkHash(algorithm: String): Boolean =
    canonicalDownloadHashAlgorithm(algorithm) in setOf("SHA-256", "SHA-512")

/** Calculate several expected hashes in one bounded read of the completed file. */
internal fun calculateDownloadDigests(
    input: InputStream,
    algorithms: Set<String>,
    checkActive: () -> Unit = {},
): Map<String, String> {
    val digests = algorithms.mapNotNull { requested ->
        canonicalDownloadHashAlgorithm(requested)?.let { it to MessageDigest.getInstance(it) }
    }.toMap()
    val buffer = ByteArray(HASH_BUFFER_BYTES)
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count > 0) digests.values.forEach { it.update(buffer, 0, count) }
        else {
            checkActive()
            val next = input.read()
            if (next < 0) break
            digests.values.forEach { it.update(next.toByte()) }
        }
    }
    checkActive()
    return digests.mapValues { (_, digest) ->
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** A resumed 206 is appendable only when both its validator and entity size still match. */
internal fun confirmedDownloadResume(
    offset: Long,
    status: Int,
    storedValidator: String?,
    responseValidator: String?,
    storedTotal: Long,
    responseTotal: Long,
): Boolean {
    if (offset <= 0L) return true
    if (status != 206 || storedValidator.isNullOrBlank() || responseValidator != storedValidator) return false
    return responseTotal > 0L && (storedTotal <= 0L || responseTotal == storedTotal)
}

/** Read the supplied stream once with a fixed-size buffer. The caller owns and closes it. */
internal fun calculateDownloadSha256(input: InputStream, checkActive: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(HASH_BUFFER_BYTES)
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count > 0) {
            digest.update(buffer, 0, count)
        } else {
            // A nonstandard provider may return zero; advance without spinning.
            checkActive()
            val next = input.read()
            if (next < 0) break
            digest.update(next.toByte())
        }
    }
    checkActive()
    return buildString(DOWNLOAD_INTEGRITY_SHA256_LENGTH) {
        digest.digest().forEach { value ->
            val unsigned = value.toInt() and 0xff
            append(SHA256_HEX[unsigned ushr 4])
            append(SHA256_HEX[unsigned and 0x0f])
        }
    }
}

internal fun safeDownloadIntegrityName(name: String?): String? = name
    ?.substringAfterLast('/')
    ?.substringAfterLast('\\')
    ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
    ?.take(120)
    ?.trim()
    ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
