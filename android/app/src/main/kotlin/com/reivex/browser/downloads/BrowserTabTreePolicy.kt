package com.reivex.browser.downloads

/** Opener-only presentation policy; it consumes IDs and never inspects or stores URLs. */
internal object BrowserTabTreePolicy {
    const val MAX_VISIBLE_TABS = 24
    const val MAX_DEPTH = 5

    data class Entry(val tabId: String, val parentId: String?, val depth: Int)
    data class Layout(val entries: List<Entry>, val treeApplied: Boolean)

    /**
     * Returns a stable preorder for valid opener relationships. If overview context is ambiguous,
     * duplicate IDs exist, or old organization state does not match live tabs, keep flat order.
     */
    fun arrange(
        liveTabIds: List<String>,
        openerByTabId: Map<String, String?>,
        privateMode: Boolean = false,
        filtered: Boolean = false,
        hasPinnedOrGroupedTabs: Boolean = false,
        organizationStateMatchesLiveTabs: Boolean = true,
        maxVisible: Int = MAX_VISIBLE_TABS,
        maxDepth: Int = MAX_DEPTH,
    ): Layout {
        val limit = maxVisible.coerceIn(0, MAX_VISIBLE_TABS)
        val ids = liveTabIds.distinct().take(MAX_VISIBLE_TABS)
        if (limit == 0 || ids.isEmpty()) return Layout(emptyList(), treeApplied = false)
        val duplicateIds = ids.size != liveTabIds.take(MAX_VISIBLE_TABS).size
        val shouldFlatten = privateMode || filtered || hasPinnedOrGroupedTabs ||
            !organizationStateMatchesLiveTabs || duplicateIds
        if (shouldFlatten) return flat(ids, limit)

        val live = ids.toSet()
        val order = ids.withIndex().associate { it.value to it.index }
        val parent = ids.associateWith { id ->
            openerByTabId[id]?.takeIf { candidate -> candidate != id && candidate in live }
        }.toMutableMap()
        breakCycles(ids, parent)

        val children = ids.associateWith { mutableListOf<String>() }
        ids.forEach { id -> parent[id]?.let { parentId -> children.getValue(parentId).add(id) } }
        val roots = ids.filter { parent[it] == null }
        val depthLimit = maxDepth.coerceIn(0, MAX_DEPTH)
        val result = ArrayList<Entry>(minOf(limit, ids.size))

        fun visit(id: String, requestedDepth: Int, emittedParent: String?) {
            if (result.size >= limit) return
            val depth = requestedDepth.coerceAtMost(depthLimit)
            val actualParent = if (requestedDepth <= depthLimit) emittedParent else null
            result += Entry(id, actualParent, depth)
            children.getValue(id).forEach { child ->
                if (result.size < limit) {
                    if (depth < depthLimit) visit(child, depth + 1, id)
                    else visit(child, depthLimit + 1, null)
                }
            }
        }

        // Root and sibling order follows the caller's existing tab order. Only opener links move
        // a child next to its parent; unrelated tabs retain their relative order.
        roots.sortedBy { order.getValue(it) }.forEach { root ->
            if (result.size < limit) visit(root, 0, null)
        }
        return Layout(result, treeApplied = true)
    }

    private fun flat(ids: List<String>, limit: Int) = Layout(
        ids.take(limit).map { Entry(tabId = it, parentId = null, depth = 0) },
        treeApplied = false,
    )

    /** Detach every node participating in a cycle, leaving the rest of the opener tree usable. */
    private fun breakCycles(ids: List<String>, parent: MutableMap<String, String?>) {
        val finished = HashSet<String>()
        for (start in ids) {
            if (start in finished) continue
            val path = ArrayList<String>()
            val pathIndex = HashMap<String, Int>()
            var current: String? = start
            while (current != null && current !in finished) {
                val cycleStart = pathIndex[current]
                if (cycleStart != null) {
                    path.subList(cycleStart, path.size).forEach { parent[it] = null }
                    break
                }
                pathIndex[current] = path.size
                path += current
                current = parent[current]
            }
            finished.addAll(path)
        }
    }
}
