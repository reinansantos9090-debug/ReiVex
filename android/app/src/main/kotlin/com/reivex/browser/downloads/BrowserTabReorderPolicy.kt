package com.reivex.browser.downloads

/** Minimal overview state needed to decide whether visual order maps unambiguously to tab order. */
internal data class BrowserTabReorderItem(
    val id: String,
    val pinned: Boolean = false,
    val groupId: String? = null,
)

/** Pure order planner. The caller applies returned IDs to its live tab list and persists them. */
internal object BrowserTabReorderPolicy {
    data class Overview(
        val profileId: String,
        val groupId: String?,
        val tabs: List<BrowserTabReorderItem>,
        val movableIds: List<String>,
    )

    fun isAvailable(
        tabs: List<BrowserTabReorderItem>,
        privateMode: Boolean,
        query: String,
        groupFilter: String?,
    ): Boolean = movableIds(tabs, privateMode, query, groupFilter) != null

    fun capture(
        tabs: List<BrowserTabReorderItem>, profileId: String, privateMode: Boolean, query: String,
        groupFilter: String?,
    ): Overview? = movableIds(tabs, privateMode, query, groupFilter)?.let {
        Overview(profileId, groupFilter, tabs.toList(), it)
    }

    private fun movableIds(
        tabs: List<BrowserTabReorderItem>, privateMode: Boolean, query: String, groupFilter: String?,
    ): List<String>? {
        if (privateMode || query.isNotBlank() || !validIds(tabs.map { it.id })) return null
        if (groupFilter == null && tabs.any { it.pinned || it.groupId != null }) return null
        return tabs.filter { !it.pinned && it.groupId == groupFilter }.map { it.id }.takeIf { it.size > 1 }
    }

    /** Resolve against fresh placements, keeping every nonmovable tab in its original slot. */
    fun resolve(expected: Overview, current: Overview?, movingId: String, targetId: String): List<String>? {
        if (expected != current) return null
        val moved = move(expected.movableIds, expected.movableIds, movingId, targetId) ?: return null
        val movable = expected.movableIds.toSet()
        val order = moved.iterator()
        return expected.tabs.map { if (it.id in movable) order.next() else it.id }
    }

    fun adjacentTarget(expected: Overview, movingId: String, direction: Int): String? {
        if (direction != -1 && direction != 1) return null
        val from = expected.movableIds.indexOf(movingId)
        return if (from < 0) null else expected.movableIds.getOrNull(from + direction)
    }

    /** Returns a new order only if the full expected snapshot is still current and the move changes it. */
    fun move(
        expectedOrderIds: List<String>,
        currentOrderIds: List<String>,
        movingId: String,
        targetId: String,
    ): List<String>? {
        if (!validIds(expectedOrderIds) || expectedOrderIds != currentOrderIds ||
            !validIds(currentOrderIds)
        ) return null
        val from = expectedOrderIds.indexOf(movingId)
        val target = expectedOrderIds.indexOf(targetId)
        if (from < 0 || target < 0 || from == target) return null
        return expectedOrderIds.toMutableList().apply {
            add(target, removeAt(from))
        }
    }

    fun moveBy(
        expectedOrderIds: List<String>,
        currentOrderIds: List<String>,
        movingId: String,
        direction: Int,
    ): List<String>? {
        if (direction != -1 && direction != 1) return null
        if (!validIds(expectedOrderIds) || expectedOrderIds != currentOrderIds ||
            !validIds(currentOrderIds)
        ) return null
        val from = expectedOrderIds.indexOf(movingId)
        val target = from + direction
        if (from < 0 || target !in expectedOrderIds.indices) return null
        return move(expectedOrderIds, currentOrderIds, movingId, expectedOrderIds[target])
    }

    private fun validIds(ids: List<String>): Boolean =
        ids.all(String::isNotBlank) && ids.distinct().size == ids.size
}
