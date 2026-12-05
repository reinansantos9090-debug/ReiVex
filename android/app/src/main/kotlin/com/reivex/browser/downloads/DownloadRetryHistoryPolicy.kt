package com.reivex.browser.downloads

/**
 * Local diagnostic metadata for failed attempts of one transfer generation.
 * The wire format accepts only numeric values and fixed enum codes: a URL,
 * cookie, exception message, host, or file path cannot be stored here.
 */
internal object DownloadRetryHistoryPolicy {
    const val MAX_ENTRIES = 16
    const val MAX_ENCODED_LENGTH = 2048
    private const val VERSION = "v1"
    private const val ABSENT = "-"

    enum class Failure(val wire: String) {
        STORAGE("storage"),
        HTTP_STATUS("http"),
        DNS("dns"),
        TIMEOUT("timeout"),
        TLS("tls"),
        CONNECTION("connection"),
        EARLY_EOF("eof"),
        INTEGRITY("integrity"),
        SESSION("session"),
        POLICY("policy"),
        OTHER("other"),
    }

    data class Event(
        val occurredAtMs: Long,
        val phase: DownloadFailureMessage.Phase,
        val failure: Failure,
        val httpStatus: Int? = null,
        /** Only when an automatic retry was actually scheduled. */
        val retryAtMs: Long? = null,
        /** Only if metered for this attempt; never infer it from saved file progress. */
        val measuredBodyBytes: Long? = null,
    ) {
        internal fun isValid(): Boolean =
            occurredAtMs > 0L &&
                (httpStatus == null || httpStatus in 100..599) &&
                (failure != Failure.HTTP_STATUS || httpStatus != null) &&
                (retryAtMs == null || retryAtMs >= occurredAtMs) &&
                (measuredBodyBytes == null || measuredBodyBytes >= 0L)
    }

    data class Entry(val sequence: Long, val event: Event)

    /**
     * Call inside the store's guarded row mutation. Duplicate/stale engine
     * callbacks must be rejected there before append; the retry-limit counter
     * is not an ordinal because user actions can reset it within a generation.
     */
    fun append(previous: String?, generation: Long, event: Event): String? {
        if (generation < 0L || !event.isValid()) return null
        val known = read(previous, generation)
        val lastSequence = known.lastOrNull()?.sequence ?: 0L
        if (lastSequence == Long.MAX_VALUE) return null
        val entries = known.takeLast(MAX_ENTRIES - 1) + Entry(lastSequence + 1L, event)
        return buildString {
            append(VERSION).append(':').append(generation)
            for ((sequence, data) in entries) {
                append('\n').append(sequence).append(',').append(data.occurredAtMs)
                    .append(',').append(data.phase.name).append(',').append(data.failure.wire)
                    .append(',').append(data.httpStatus?.toString() ?: ABSENT)
                    .append(',').append(data.retryAtMs?.toString() ?: ABSENT)
                    .append(',').append(data.measuredBodyBytes?.toString() ?: ABSENT)
            }
        }
    }

    /** An unknown version or foreign generation is never rendered as today's history. */
    fun read(encoded: String?, generation: Long): List<Entry> {
        if (generation < 0L || encoded.isNullOrEmpty() || encoded.length > MAX_ENCODED_LENGTH) {
            return emptyList()
        }
        val rows = encoded.split('\n')
        if (rows.first() != "$VERSION:$generation" || rows.size > MAX_ENTRIES + 1) return emptyList()
        return buildList {
            for (row in rows.drop(1)) {
                val entry = row.toEntry() ?: continue
                if (entry.sequence > (lastOrNull()?.sequence ?: 0L)) add(entry)
            }
        }
    }

    private fun String.toEntry(): Entry? {
        val fields = split(',', limit = 8)
        if (fields.size != 7) return null
        val sequence = fields[0].canonicalUnsigned()?.takeIf { it > 0L }
            ?: return null
        val occurredAtMs = fields[1].canonicalUnsigned() ?: return null
        val phase = DownloadFailureMessage.Phase.entries.firstOrNull { it.name == fields[2] }
            ?: return null
        val failure = Failure.entries.firstOrNull { it.wire == fields[3] } ?: return null
        val httpStatus = if (fields[4] == ABSENT) null else
            fields[4].canonicalUnsigned()?.takeIf { it in 100L..599L }?.toInt() ?: return null
        val retryAt = if (fields[5] == ABSENT) null else fields[5].canonicalUnsigned() ?: return null
        val bytes = if (fields[6] == ABSENT) null else fields[6].canonicalUnsigned() ?: return null
        return Event(occurredAtMs, phase, failure, httpStatus, retryAt, bytes)
            .takeIf(Event::isValid)?.let { Entry(sequence, it) }
    }

    private fun String.canonicalUnsigned(): Long? =
        takeIf { it.length in 1..19 && (it.length == 1 || it[0] != '0') && it.all { ch -> ch in '0'..'9' } }
            ?.toLongOrNull()
}
