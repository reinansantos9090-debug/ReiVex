package com.reivex.browser.filehub

/** Input copied from already-visible local records; this policy performs no storage inspection. */
internal object StorageDownloadTriagePolicy {
    const val MAX_RESULTS = 200

    enum class Category { LARGE, OLDER }

    data class Record(
        val stableId: String,
        val present: Boolean,
        val completed: Boolean,
        val knownBytes: Long?,
        val completedAtEpochMillis: Long?,
    )

    data class Options(
        val category: Category,
        val minimumBytes: Long = 0,
        /** Older means completed at or before this real timestamp. */
        val completedAtOrBeforeEpochMillis: Long? = null,
        val limit: Int = MAX_RESULTS,
    )

    /** Returns stable identities only; callers retain their existing visible record for display. */
    fun select(records: List<Record>, options: Options): List<String> {
        if (options.limit <= 0) return emptyList()
        val limit = options.limit.coerceAtMost(MAX_RESULTS)
        if (options.category == Category.LARGE && options.minimumBytes < 0) return emptyList()
        if (options.category == Category.OLDER && options.completedAtOrBeforeEpochMillis == null) return emptyList()

        val eligible = records.asSequence()
            .filter { it.stableId.isNotBlank() && it.stableId.length <= MAX_ID_LENGTH }
            .filter { it.present && it.completed }
            .filter { record ->
                when (options.category) {
                    Category.LARGE -> record.knownBytes != null && record.knownBytes >= options.minimumBytes
                    Category.OLDER -> record.completedAtEpochMillis != null &&
                        record.completedAtEpochMillis <= checkNotNull(options.completedAtOrBeforeEpochMillis)
                }
            }
            // A duplicated identity makes the caller's lookup ambiguous, so suppress all copies.
            .toList()
        val duplicates = eligible.groupingBy(Record::stableId).eachCount().filterValues { it > 1 }.keys
        val unique = eligible.filterNot { it.stableId in duplicates }
        val ordered = when (options.category) {
            Category.LARGE -> unique.sortedWith(compareByDescending<Record> { it.knownBytes }.thenBy { it.stableId })
            Category.OLDER -> unique.sortedWith(compareBy<Record> { it.completedAtEpochMillis }.thenBy { it.stableId })
        }
        return ordered.take(limit).map(Record::stableId)
    }

    private const val MAX_ID_LENGTH = 256
}
