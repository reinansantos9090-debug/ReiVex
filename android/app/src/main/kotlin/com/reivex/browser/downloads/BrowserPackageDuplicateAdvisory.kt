package com.reivex.browser.downloads

/** Exact request identity only, never a claim that two links have the same content. */
internal object BrowserPackageDuplicateAdvisory {
    const val MAX_LINKS = 256
    const val LOOKUP_BATCH = 48

    data class Plan(val bySignature: Map<String, String>, val limited: Boolean)

    fun plan(
        exactLinks: List<String>,
        workspaceId: String,
        signature: (url: String, workspaceId: String, browserProfileBound: Boolean) -> String,
    ): Plan {
        val unique = exactLinks.take(MAX_LINKS).distinct()
        val pairs = unique.map { url ->
            // The package submits the raw candidate with sessionWorkspaceId set, even for
            // the Padrão profile. Never strip query/fragment, normalize, or match an
            // unbound download made outside that browser workspace.
            signature(url, workspaceId, true) to url
        }
        // Fail closed rather than attributing a query result to an ambiguous link.
        val collisions = pairs.groupingBy { it.first }.eachCount()
        return Plan(pairs.filter { collisions[it.first] == 1 }.toMap(), exactLinks.size > MAX_LINKS)
    }

    fun exactMatches(plan: Plan, matchedSignatures: Set<String>): Set<String> =
        matchedSignatures.mapNotNullTo(linkedSetOf()) { plan.bySignature[it] }

    fun queueStateCanBeReused(state: String): Boolean = when (state) {
        "CANCELLED", "CORRUPT", "ERROR" -> false
        else -> true
    }
}
