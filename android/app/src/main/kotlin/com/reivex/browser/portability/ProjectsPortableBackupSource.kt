package com.reivex.browser.portability

import com.reivex.browser.projects.EntryKind
import com.reivex.browser.projects.Priority
import com.reivex.browser.projects.Project
import com.reivex.browser.projects.ProjectEntry
import com.reivex.browser.projects.ProjectsBackup
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.projects.TaskStatus
import java.security.MessageDigest

/** Projects live in one database; no unrelated stores or settings are mutated by restore. */
class ProjectsPortableBackupSource(private val projects: ProjectsStore) : PortableBackupSource {
    override val scopeDescription = "Inclui projetos (inclusive favoritos), tarefas, notas, documentos e links. Não inclui filtros salvos, histórico do navegador nem configurações."

    override suspend fun snapshot(): PortableSnapshot = projects.exportSnapshot().portable()

    override fun checkSupported(incoming: PortableSnapshot) {
        requirePortable(incoming.favorites.isEmpty() && incoming.history.isEmpty() &&
            incoming.preferences == PortablePreferences(), PortableBackupException.Reason.VERSION)
    }

    override suspend fun restore(preview: PortableRestorePreview, mode: PortableRestoreMode) {
        checkSupported(preview.incoming)
        projects.updateBackup { existing ->
            val resolved = preview.resolve(existing.portable(), mode)
            val keep = mode == PortableRestoreMode.MERGE_KEEP_LOCAL
            val localProjects = if (keep) existing.projects.associateBy { it.id } else emptyMap()
            val localEntries = if (keep) existing.entries.associateBy { it.id } else emptyMap()
            ProjectsBackup(
                projects = resolved.projects.map { localProjects[it.id] ?: it.project() },
                entries = resolved.entries.map { localEntries[it.id] ?: it.entry() },
                filters = existing.filters,
            )
        }
    }
}

private fun ProjectsBackup.portable(): PortableSnapshot {
    val digest = MessageDigest.getInstance("SHA-256")
    // Track changes to the raw links also, but never give the decoder or encoder those links.
    fun raw(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update("${bytes.size}:".toByteArray(Charsets.US_ASCII))
        digest.update(bytes)
    }
    projects.sortedBy { it.id }.forEach { raw(it.id); raw(it.repository); raw(it.website) }
    entries.sortedBy { it.id }.forEach { raw(it.id); raw(it.url) }

    return PortableSnapshot(
        projects = projects.map {
            PortableProject(it.id, it.name, it.description, it.category, it.language, it.technology,
                portableWebUrl(it.repository), portableWebUrl(it.website, originOnly = true),
                it.version, it.status, it.icon, it.favorite, it.archived, it.created, it.tags,
                it.priority.name, it.sortOrder)
        },
        entries = entries.map {
            PortableEntry(it.id, it.projectId, it.kind.name, it.title, it.body, portableWebUrl(it.url, originOnly = true),
                it.priority.name, it.status.name, it.deadline, it.created, it.completedAt)
        },
        localRevision = digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) },
    )
}

private fun PortableProject.project() = Project(
    id, name, description, category, language, technology, repository, website, version, status, icon,
    favorite, archived, created, tags, Priority.valueOf(priority), sortOrder,
)

private fun PortableEntry.entry() = ProjectEntry(
    id, projectId, EntryKind.valueOf(kind), title, body, url, Priority.valueOf(priority),
    TaskStatus.valueOf(status), deadline, created, completedAt,
)
