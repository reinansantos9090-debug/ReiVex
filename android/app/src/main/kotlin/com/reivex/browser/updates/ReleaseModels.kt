package com.reivex.browser.updates

import com.reivex.browser.projects.Project

data class ReleaseSource(
    val id: String,
    val project: String,
    val repository: String,
    val knownTag: String = "",
    val includePrerelease: Boolean = false,
    val projectId: String? = null,
) {
    companion object {
        private val slug = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")
        fun validRepo(value: String): Boolean = slug.matches(value) && value.substringAfter('/') !in setOf(".", "..")
    }
}

data class ReleaseAsset(val name: String, val size: Long)

data class ProjectRelease(
    val id: Long,
    val tag: String,
    val title: String,
    val notes: String,
    val publishedAt: String,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
    val opened: Boolean = false,
    val installationConfirmed: Boolean = false,
)

data class ReleaseStatus(
    val source: ReleaseSource,
    val releases: List<ProjectRelease> = emptyList(),
    val lastAttempt: Long = 0,
    val lastSuccess: Long = 0,
    val error: String? = null,
    val consecutiveFailures: Int = 0,
    val projectLinkState: ProjectLinkState = ProjectLinkState.MANUAL,
)

enum class ProjectLinkState { MANUAL, LINKED, LOADING, MISSING, UNAVAILABLE }

/** Update only a presentation copy. Persisted fallback and cached releases remain unchanged. */
internal fun ReleaseStatus.withLocalProject(
    project: Project?,
    projectsLoaded: Boolean = true,
    projectsFailed: Boolean = false,
): ReleaseStatus {
    val expected = source.projectId ?: return this
    val local = project?.takeIf { it.id == expected }
    val state = when {
        projectsFailed -> ProjectLinkState.UNAVAILABLE
        !projectsLoaded -> ProjectLinkState.LOADING
        local == null -> ProjectLinkState.MISSING
        else -> ProjectLinkState.LINKED
    }
    return copy(
        source = source.copy(
            project = if (state == ProjectLinkState.LINKED) local!!.name else source.project,
            // Never fire a false update when a link cannot be resolved or has no version.
            knownTag = if (state == ProjectLinkState.LINKED) local!!.version.trim() else "",
        ),
        projectLinkState = state,
    )
}

enum class TagRelation { NEWER, OLDER, SAME, UNCOMPARABLE }

private val versionPattern = Regex(
    "^[vV]?(0|[1-9][0-9]{0,17})\\.(0|[1-9][0-9]{0,17})\\.(0|[1-9][0-9]{0,17})(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$",
)
private fun tagParts(tag: String): List<String>? {
    if (tag.length > 200) return null
    val match = versionPattern.matchEntire(tag) ?: return null
    if (match.groupValues[4].split('.').any { part ->
            part.length > 1 && part.startsWith('0') && part.all { it in '0'..'9' }
        }) return null
    return match.groupValues.drop(1)
}

fun compareReleaseTag(candidate: String, known: String): TagRelation {
    if (known.isBlank()) return TagRelation.UNCOMPARABLE
    if (candidate == known) return TagRelation.SAME
    val a = tagParts(candidate) ?: return TagRelation.UNCOMPARABLE
    val b = tagParts(known) ?: return TagRelation.UNCOMPARABLE
    fun relation(n: Int) = if (n < 0) TagRelation.OLDER else if (n > 0) TagRelation.NEWER else TagRelation.SAME
    repeat(3) { i ->
        val comparison = a[i].toLong().compareTo(b[i].toLong())
        if (comparison != 0) return relation(comparison)
    }
    if (a[3] == b[3]) return TagRelation.SAME
    if (a[3].isEmpty()) return TagRelation.NEWER
    if (b[3].isEmpty()) return TagRelation.OLDER
    val preA = a[3].split('.')
    val preB = b[3].split('.')
    repeat(minOf(preA.size, preB.size)) { i ->
        val left = preA[i]
        val right = preB[i]
        val leftNumeric = left.all { it in '0'..'9' }
        val rightNumeric = right.all { it in '0'..'9' }
        val n = when {
            leftNumeric && rightNumeric -> left.length.compareTo(right.length).takeIf { it != 0 } ?: left.compareTo(right)
            leftNumeric -> -1
            rightNumeric -> 1
            else -> left.compareTo(right)
        }
        if (n != 0) return relation(n)
    }
    return relation(preA.size.compareTo(preB.size))
}

/** Prefill only the repository path, never reuse sensitive link metadata. */
internal fun extractGitHubRepository(value: String): String? = runCatching {
    val url = java.net.URI(value.trim())
    if (!url.scheme.equals("https", ignoreCase = true) || !url.host.equals("github.com", ignoreCase = true) ||
        url.rawUserInfo != null || (url.port != -1 && url.port != 443)) return null
    url.rawPath.orEmpty().trim('/').removeSuffix(".git").takeIf(ReleaseSource::validRepo)
}.getOrNull()
