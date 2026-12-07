package com.reivex.browser.downloads

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest

internal const val METALINK_PIECES = "metalinkPieces"
internal const val METALINK_RECHECK_PREFIX = "metalinkRecheckPrefix"

/** Complete, ordered SHA-256 or SHA-512 checksums from an approved Metalink v4 file. */
@ConsistentCopyVisibility
internal data class MetalinkPieces private constructor(
    val size: Long,
    val length: Long,
    val algorithm: String,
    private val hashes: List<String>,
) {
    fun verifiedPrefix(input: InputStream, committedBytes: Long, stillActive: () -> Boolean): Long? {
        val buffer = ByteArray(64 * 1024)
        val digest = MessageDigest.getInstance(algorithm)
        var verified = 0L
        for (hash in hashes) {
            val pieceLength = minOf(length, size - verified)
            if (pieceLength > committedBytes - verified) break
            var remaining = pieceLength
            while (remaining > 0) {
                if (!stillActive()) return null
                val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read <= 0) return verified
                digest.update(buffer, 0, read)
                remaining -= read
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != hash) break
            verified += pieceLength
        }
        return verified
    }

    fun toJson(): JSONObject = JSONObject().put("size", size).put("length", length)
        .put("algorithm", algorithm).put("hashes", JSONArray(hashes))

    companion object {
        private const val MAX_HASHES = 7_000 // More hashes than fit in a 512 KiB manifest.

        fun fromJson(json: JSONObject): MetalinkPieces? {
            val hashes = json.optJSONArray("hashes") ?: return null
            if (hashes.length() !in 1..MAX_HASHES) return null
            return create(json.optLong("size"), json.optLong("length"), json.optString("algorithm"),
                List(hashes.length()) { hashes.optString(it) })
        }

        fun create(size: Long, length: Long, type: String, hashes: List<String>): MetalinkPieces? {
            if (size <= 0 || length <= 0 || hashes.size !in 1..MAX_HASHES ||
                (size - 1) / length + 1 != hashes.size.toLong()
            ) return null
            val algorithm = canonicalDownloadHashAlgorithm(type)?.takeIf(::strongMetalinkHash) ?: return null
            val normalized = hashes.map { normalizeExpectedDownloadDigest(it, algorithm) ?: return null }
            return MetalinkPieces(size, length, algorithm, normalized)
        }
    }
}
