package com.reivex.browser.downloads

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal const val SPARSE_HTTP_CHECKPOINT = "sparseHttpV1"

/** Only data already synced by the progressive HTTP writer belongs here. */
internal data class SparseHttpPart(val range: ProgressiveByteRange, val sha256: String)

internal class SparseHttpCheckpoint(
    val total: Long,
    val generation: Long,
    val resourceFingerprint: String,
    val validator: String,
    initial: List<SparseHttpPart> = emptyList(),
) {
    private val pieces = initial.toMutableList()

    fun record(offset: Long, bytes: ByteArray, previousPrefix: Long, newPrefix: Long) {
        pieces.removeAll { it.range.endExclusive <= newPrefix }
        if (offset <= previousPrefix || offset <= newPrefix || pieces.size >= MAX_PARTS ||
            bytes.size !in 1..MAX_PART_BYTES
        ) return
        pieces += SparseHttpPart(ProgressiveByteRange(offset, offset + bytes.size), hash(bytes))
    }

    fun store(row: JSONObject) {
        if (pieces.isEmpty()) {
            row.remove(SPARSE_HTTP_CHECKPOINT)
            return
        }
        val entries = JSONArray()
        pieces.sortedBy { it.range.start }.forEach {
            entries.put(JSONObject().put("start", it.range.start).put("end", it.range.endExclusive).put("sha256", it.sha256))
        }
        row.put(SPARSE_HTTP_CHECKPOINT, JSONObject().put("total", total).put("generation", generation)
            .put("resource", resourceFingerprint).put("etag", validator).put("parts", entries))
    }

    companion object {
        private const val MAX_PARTS = 12
        private const val MAX_PART_BYTES = 4 * 1024 * 1024
        private val digestPattern = Regex("[a-f0-9]{64}")

        fun eligibleTag(tag: String): Boolean = tag.length <= 512 && RangeFallbackCheckpoint.strong(tag)

        fun canKeep(row: JSONObject): Boolean {
            val saved = row.optJSONObject(SPARSE_HTTP_CHECKPOINT) ?: return false
            return eligibleTag(row.optString("validator")) &&
                saved.optString("etag") == row.optString("validator") &&
                saved.optLong("total", -1) == row.optLong("total", -2) &&
                saved.optLong("generation", -1) == row.optLong("generation", 0) &&
                saved.optString("resource") == row.optString("rangeFallbackResource") &&
                digestPattern.matches(saved.optString("resource")) &&
                (saved.optJSONArray("parts")?.length() ?: 0) in 1..MAX_PARTS
        }

        fun restore(
            saved: JSONObject?,
            total: Long,
            generation: Long,
            resource: String,
            etag: String,
            prefix: Long,
            length: Long,
            readAt: (Long, ByteArray, Int, Int) -> Int,
        ): List<SparseHttpPart> {
            if (saved == null || total <= prefix || prefix < 0 || length < prefix ||
                !eligibleTag(etag) || !digestPattern.matches(resource) ||
                saved.optLong("total", -1) != total || saved.optLong("generation", -1) != generation ||
                saved.optString("etag") != etag || saved.optString("resource") != resource
            ) return emptyList()
            val entries = saved.optJSONArray("parts") ?: return emptyList()
            if (entries.length() !in 1..MAX_PARTS) return emptyList()
            val parts = ArrayList<SparseHttpPart>(entries.length())
            var previousEnd = prefix
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: return emptyList()
                val start = entry.optLong("start", -1)
                val end = entry.optLong("end", -1)
                val sha = entry.optString("sha256")
                if (start <= prefix || start < previousEnd || end <= start || end > total || end > length ||
                    end - start > MAX_PART_BYTES || !digestPattern.matches(sha)
                ) return emptyList()
                parts += SparseHttpPart(ProgressiveByteRange(start, end), sha)
                previousEnd = end
            }
            val buffer = ByteArray(minOf(MAX_PART_BYTES, 64 * 1024))
            return parts.filter { part ->
                val digest = MessageDigest.getInstance("SHA-256")
                var position = part.range.start
                while (position < part.range.endExclusive) {
                    val wanted = minOf(buffer.size.toLong(), part.range.endExclusive - position).toInt()
                    val read = readAt(position, buffer, 0, wanted)
                    if (read !in 1..wanted) break
                    digest.update(buffer, 0, read)
                    position += read
                }
                position == part.range.endExclusive && hex(digest.digest()) == part.sha256
            }
        }

        private fun hash(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun hex(value: ByteArray): String = buildString(value.size * 2) {
            val alphabet = "0123456789abcdef"
            for (byte in value) {
                val number = byte.toInt() and 255
                append(alphabet[number shr 4])
                append(alphabet[number and 15])
            }
        }
    }
}
