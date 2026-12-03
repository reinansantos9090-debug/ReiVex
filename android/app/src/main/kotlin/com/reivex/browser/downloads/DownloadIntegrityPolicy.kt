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
    return if (calculated == supplied) DownloadIntegrityMatch.MATCH else DownloadIntegrityMatch.MISMATCH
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
