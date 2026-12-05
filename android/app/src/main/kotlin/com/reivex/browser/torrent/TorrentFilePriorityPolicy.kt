package com.reivex.browser.torrent

/** Pure mapping from stable per-file identities to explicit user preferences. */
internal object TorrentFilePriorityPolicy {
    const val MAX_FILES = 10_000
    private const val MAX_ID_LENGTH = 512

    enum class Preference { SKIPPED, NORMAL, HIGH }

    /** A missing preference means preserve jlibtorrent's current/default priority. */
    data class FilePreference(val fileId: String, val preference: Preference)
    data class Assignment(val index: Int, val fileId: String, val preference: Preference?)

    /**
     * Assignments are indexed only from current metadata. Unknown, duplicate, or malformed IDs
     * are never turned into an index; duplicate metadata IDs reject the mapping as ambiguous.
     */
    fun assignments(metadataFileIds: List<String>, preferences: List<FilePreference>): List<Assignment>? {
        if (metadataFileIds.size > MAX_FILES || metadataFileIds.any { !validId(it) }) return null
        if (metadataFileIds.toSet().size != metadataFileIds.size) return null
        val currentIds = metadataFileIds.toHashSet()
        val effective = preferences.asSequence()
            .filter { validId(it.fileId) && it.fileId in currentIds }
            .groupBy(FilePreference::fileId)
            .mapNotNull { (id, entries) -> entries.singleOrNull()?.let { id to it.preference } }
            .toMap()
        return metadataFileIds.mapIndexed { index, id -> Assignment(index, id, effective[id]) }
    }

    private fun validId(value: String): Boolean = value.isNotBlank() && value.length <= MAX_ID_LENGTH &&
        value.none { it.isISOControl() }
}
