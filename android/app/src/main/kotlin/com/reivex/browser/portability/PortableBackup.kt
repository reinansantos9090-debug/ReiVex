package com.reivex.browser.portability

import java.net.URI
import java.util.Collections
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale

data class PortableProject(
    val id: String, val name: String, val description: String = "", val category: String = "",
    val language: String = "", val technology: String = "", val repository: String = "",
    val website: String = "", val version: String = "", val status: String = "", val icon: String = "",
    val favorite: Boolean = false, val archived: Boolean = false, val created: Long = 0,
    val tags: List<String> = emptyList(), val priority: String = "NORMAL", val sortOrder: Int = 0,
)

data class PortableEntry(
    val id: String, val projectId: String, val kind: String, val title: String,
    val body: String = "", val url: String = "", val priority: String = "NORMAL",
    val status: String = "TODO", val deadline: String = "", val created: Long = 0, val completedAt: Long? = null,
)

data class PortablePage(val id: String, val title: String, val url: String, val visited: Long = 0)

data class PortablePreferences(val browserProtection: Boolean? = null)

data class PortableSnapshot(
    val projects: List<PortableProject> = emptyList(),
    val entries: List<PortableEntry> = emptyList(),
    val favorites: List<PortablePage> = emptyList(),
    val history: List<PortablePage> = emptyList(),
    val preferences: PortablePreferences = PortablePreferences(),
    /** Local-only revision; never serialized or exported. */
    val localRevision: String? = null,
)

/**
 * Snapshot only explicit records that are safe to share. Pass only ordinary browser data,
 * never private sessions, downloads, history of transfer URLs, or arbitrary app settings.
 */
interface PortableBackupSource {
    val scopeDescription: String get() = "Inclui projetos, tarefas e notas."
    fun checkSupported(incoming: PortableSnapshot) {}

    suspend fun snapshot(): PortableSnapshot

    /**
     * Read current records, call [PortableRestorePreview.resolve] with them and apply the
     * result inside one transaction, or fail without writes. Never clear nonportable data.
     */
    suspend fun restore(preview: PortableRestorePreview, mode: PortableRestoreMode)
}

enum class PortableRestoreMode { MERGE_KEEP_LOCAL, REPLACE_PORTABLE }

class PortableBackupException internal constructor(val reason: Reason) : IllegalArgumentException(reason.name) {
    enum class Reason { SIZE, FORMAT, VERSION, CHECKSUM, STALE }
}

internal fun requirePortable(condition: Boolean, reason: PortableBackupException.Reason = PortableBackupException.Reason.FORMAT) {
    if (!condition) throw PortableBackupException(reason)
}

class PortableRestorePreview private constructor(
    val incoming: PortableSnapshot,
    val conflicts: Int,
    val localRecordCount: Int,
    private val expected: String,
    private val expectedRevision: String?,
) {
    fun resolve(current: PortableSnapshot, mode: PortableRestoreMode): PortableSnapshot {
        requirePortable(
            current.localRevision == expectedRevision && PortableBackupCodec.fingerprint(current) == expected,
            PortableBackupException.Reason.STALE,
        )
        if (mode == PortableRestoreMode.REPLACE_PORTABLE) return incoming
        // Preserve values for existing IDs. New children of a conflicting project also
        // stay pending in the backup: they may belong to a differently edited project.
        val conflictsInProjects = changedIds(current.projects, incoming.projects, PortableProject::id)
        val merged = PortableSnapshot(
            projects = merge(current.projects, incoming.projects, PortableProject::id),
            entries = merge(current.entries, incoming.entries.filterNot { it.projectId in conflictsInProjects }, PortableEntry::id),
            favorites = merge(current.favorites, incoming.favorites, PortablePage::id),
            history = merge(current.history, incoming.history, PortablePage::id),
            preferences = if (current.preferences.browserProtection != null) current.preferences else incoming.preferences,
        )
        PortableBackupCodec.validate(merged)
        return merged
    }

    companion object {
        fun create(incoming: PortableSnapshot, current: PortableSnapshot): PortableRestorePreview {
            val stable = incoming.canonical().copy(localRevision = null)
            PortableBackupCodec.validate(stable)
            return PortableRestorePreview(
                stable,
                changedIds(current.projects, stable.projects, PortableProject::id).size +
                    changedIds(current.entries, stable.entries, PortableEntry::id).size +
                    changedIds(current.favorites, stable.favorites, PortablePage::id).size +
                    changedIds(current.history, stable.history, PortablePage::id).size +
                    if (current.preferences.browserProtection != null &&
                        stable.preferences.browserProtection != null && current.preferences != stable.preferences
                    ) 1 else 0,
                current.projects.size + current.entries.size + current.favorites.size + current.history.size,
                PortableBackupCodec.fingerprint(current),
                current.localRevision,
            )
        }
    }
}

private fun <T> changedIds(local: List<T>, incoming: List<T>, key: (T) -> String): Set<String> {
    val byId = local.associateBy(key)
    return incoming.mapNotNullTo(hashSetOf()) { item ->
        key(item).takeIf { byId[it]?.let { localItem -> localItem != item } == true }
    }
}

private fun <T> merge(local: List<T>, incoming: List<T>, key: (T) -> String): List<T> {
    val localIds = local.mapTo(hashSetOf(), key)
    return local + incoming.filterNot { key(it) in localIds }
}

internal fun PortableSnapshot.canonical(): PortableSnapshot = copy(
    projects = Collections.unmodifiableList(projects.sortedBy { it.id }.map { it.copy(tags = Collections.unmodifiableList(it.tags.toList())) }),
    entries = Collections.unmodifiableList(entries.sortedBy { it.id }),
    favorites = Collections.unmodifiableList(favorites.sortedBy { it.id }),
    history = Collections.unmodifiableList(history.sortedBy { it.id }),
)

/**
 * Queries, fragments and URL credentials are never portable. For browser favorites and
 * normal history use an origin only; paths can contain opaque keys or private identifiers.
 */
fun portableWebUrl(value: String, originOnly: Boolean = false): String {
    if (value.length > 2048 || value.isBlank()) return ""
    val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return ""
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme !in setOf("https", "http") || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.port !in -1..65535 || uri.port == 0
    ) return ""
    val origin = "$scheme://" + uri.host.lowercase(Locale.ROOT) +
        (if (uri.port == -1) "" else ":${uri.port}")
    // Retain only recognizable repository paths. Arbitrary paths can carry opaque
    // sharing credentials, even without an obvious query.
    val repoPath = uri.rawPath.orEmpty()
    val publicRepoPath = uri.host.lowercase(Locale.ROOT) in setOf("github.com", "gitlab.com", "codeberg.org", "bitbucket.org") &&
        repoPath.matches(Regex("/[A-Za-z0-9][A-Za-z0-9_.-]{0,99}/[A-Za-z0-9][A-Za-z0-9_.-]{0,99}/?"))
    return origin + if (originOnly || !publicRepoPath || uri.rawQuery != null || uri.rawFragment != null) "" else repoPath
}

internal fun validPortableDate(value: String) = value.isEmpty() ||
    (value.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) && runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(value)
    }.getOrNull() != null)

internal fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
