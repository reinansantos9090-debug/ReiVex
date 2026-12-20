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

/**
 * Identity evidence for one representation of a direct download.
 *
 * A strong ETag and a Last-Modified date may be sent as If-Range. A weak
 * ETag must never be sent as If-Range (RFC 9110: it can never match there),
 * but storing it still lets a later 206 prove it is the same representation
 * the saved prefix came from, together with the exact total size.
 */
internal data class DownloadResumeIdentity(
    val strongEtag: String? = null,
    val weakEtag: String? = null,
    val lastModified: String? = null,
) {
    /** The only values allowed in If-Range: strong ETag, else the date. */
    val ifRangeValidator: String? get() = strongEtag ?: lastModified
    val isEmpty: Boolean get() = strongEtag == null && weakEtag == null && lastModified == null
}

/** Last-Modified is usable only as a real HTTP-date, never arbitrary text. */
internal fun downloadLastModifiedValidator(value: String?): String? =
    value?.trim()?.takeIf {
        it.length in 20..64 && it.endsWith("GMT") &&
            it.none { char -> char.isISOControl() }
    }

/** The value that may be sent as If-Range, or null for weak/garbage input. */
internal fun downloadIfRangeValidator(value: String?): String? {
    val candidate = value?.trim()?.takeIf(String::isNotBlank) ?: return null
    return candidate.takeIf { RangeFallbackCheckpoint.strong(it) }
        ?: downloadLastModifiedValidator(candidate)
}

internal fun downloadResumeIdentity(etag: String?, lastModified: String?): DownloadResumeIdentity {
    val tag = etag?.trim()?.takeIf(String::isNotBlank)
    return DownloadResumeIdentity(
        strongEtag = tag?.takeIf { RangeFallbackCheckpoint.strong(it) },
        weakEtag = tag?.takeIf {
            it.startsWith("W/") && RangeFallbackCheckpoint.strong(it.drop(2))
        },
        lastModified = downloadLastModifiedValidator(lastModified),
    )
}

/**
 * Rebuild the stored identity. Rows written before weak ETag/Last-Modified
 * had their own fields keep the single legacy "validator" (strong ETag or
 * date); explicit fields, when present, win over that legacy value.
 */
internal fun storedDownloadResumeIdentity(
    validator: String?,
    weakEtag: String?,
    lastModified: String?,
): DownloadResumeIdentity {
    val legacy = downloadResumeIdentity(
        validator?.takeIf { it.trim().startsWith("\"") || it.trim().startsWith("W/") },
        validator?.takeUnless { it.trim().startsWith("\"") || it.trim().startsWith("W/") },
    )
    val explicit = downloadResumeIdentity(weakEtag, lastModified)
    return DownloadResumeIdentity(
        strongEtag = legacy.strongEtag,
        weakEtag = explicit.weakEtag ?: legacy.weakEtag,
        lastModified = explicit.lastModified ?: legacy.lastModified,
    )
}

/**
 * Whether a 206 may be appended to the saved prefix.
 *
 * The range must start exactly at the saved offset and its declared length
 * must agree with Content-Length when present. A changed total, a changed
 * strong ETag, or a changed Last-Modified/weak ETag with no stronger match
 * means the server indicated a different representation: do not append.
 * When the server never gave any validator, an exact total match on a
 * well-formed 206 is enough to keep the prefix instead of restarting from
 * zero on every pause; a server that once gave a strong ETag must repeat
 * it, so a missing strong ETag still refuses the append.
 */
internal fun confirmedDownloadResume(
    offset: Long,
    status: Int,
    stored: DownloadResumeIdentity,
    response: DownloadResumeIdentity,
    storedTotal: Long,
    responseTotal: Long,
    rangeStart: Long?,
    rangeEnd: Long?,
    contentLength: Long,
): Boolean {
    if (offset <= 0L) return true
    if (status != 206 || rangeStart != offset) return false
    if (rangeEnd == null || rangeEnd < offset) return false
    if (responseTotal > 0L && rangeEnd >= responseTotal) return false
    if (contentLength >= 0L && contentLength != rangeEnd - offset + 1L) return false
    if (storedTotal > 0L && responseTotal > 0L && responseTotal != storedTotal) return false
    // An unknown complete length ("bytes a-b/*") is appendable only with a
    // stored total anchoring where EOF must land; otherwise a capped range
    // would look like a finished file.
    if (responseTotal <= 0L && (storedTotal <= 0L || rangeEnd >= storedTotal)) return false
    val sizeConfirmed = storedTotal > 0L && responseTotal == storedTotal
    if (stored.strongEtag != null) {
        // A stored strong tag is decisive: only the same tag appends, even
        // if a date still matches. A strong tag that only appears now does
        // not veto a matching date/weak tag/size below.
        return stored.strongEtag == response.strongEtag &&
            (sizeConfirmed || storedTotal <= 0L || responseTotal <= 0L)
    }
    if (stored.lastModified != null && response.lastModified != null) {
        if (stored.lastModified != response.lastModified) return false
        if (stored.weakEtag != null && response.weakEtag != null &&
            stored.weakEtag != response.weakEtag
        ) return false
        return sizeConfirmed || storedTotal <= 0L || responseTotal <= 0L
    }
    if (stored.weakEtag != null && response.weakEtag != null) {
        // Weak tags only prove semantic equivalence, so the exact total
        // must also match before bytes are appended.
        return stored.weakEtag == response.weakEtag && sizeConfirmed
    }
    // No comparable validator pair and no contradiction above: keep the
    // prefix only when the exact total size confirms the same entity.
    return sizeConfirmed
}

/** Compatibility form for callers holding a single stored validator. */
internal fun confirmedDownloadResume(
    offset: Long,
    status: Int,
    storedValidator: String?,
    responseValidator: String?,
    storedTotal: Long,
    responseTotal: Long,
): Boolean = confirmedDownloadResume(
    offset, status,
    storedDownloadResumeIdentity(storedValidator, null, null),
    storedDownloadResumeIdentity(responseValidator, null, null),
    storedTotal, responseTotal,
    rangeStart = offset,
    rangeEnd = if (responseTotal > offset) responseTotal - 1L else offset,
    contentLength = -1L,
)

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
