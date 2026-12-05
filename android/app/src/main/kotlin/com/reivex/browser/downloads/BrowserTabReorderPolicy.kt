package com.reivex.browser.downloads

/** Minimal overview state needed to decide whether visual order maps unambiguously to tab order. */
internal data class BrowserTabReorderItem(
    val id: String,
    val pinned: Boolean = false,
    val groupId: String? = null,
)

/** Pure order planner. The caller applies returned IDs to its live tab list and persists them. */
internal object BrowserTabReorderPolicy {
    fun isAvailable(
        tabs: List<BrowserTabReorderItem>,
        privateMode: Boolean,
        query: String,
        groupFilter: String?,
    ): Boolean = tabs.size > 1 && !privateMode && query.isBlank() && groupFilter == null && validIds(tabs.map { it.id }) &&
        tabs.none { it.pinned || it.groupId != null }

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
