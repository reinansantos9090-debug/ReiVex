package com.reivex.browser.downloads

/** The only tab data needed to calculate a batch close. No URL, title, headers, or session data. */
internal data class BrowserTabBatchItem(val id: String, val pinned: Boolean)

internal enum class BrowserTabBatchOperation { CLOSE_OTHERS, CLOSE_TO_RIGHT }

/** Close-to-right is offered only when the overview has one unfiltered, ungrouped flat list. */
internal enum class BrowserTabBatchDisplay { FLAT_UNFILTERED, FILTERED_OR_GROUPED }

internal data class BrowserTabBatchPlan(
    val operation: BrowserTabBatchOperation,
    val anchorId: String,
    val activeTabId: String,
    val closeTabIds: List<String>,
    val requiresConfirmation: Boolean,
    /** Snapshot needed to reject stale plans before applying them. */
    val basisTabs: List<BrowserTabBatchItem>,
    /** For CLOSE_TO_RIGHT, this is the exact unfiltered order shown by the overview. */
    val visualOrderIds: List<String>?,
)

/**
 * Pure close planning for normal BrowserTabOverview tabs.
 * Close Others follows the complete underlying normal-tab list. Close To Right follows the exact
 * visual order supplied by an unfiltered, ungrouped overview (including its pinned-first layout).
 * Pins and the anchor are never targets. The caller confirms when requiresConfirmation is true,
 * then calls resolve against the latest list/selection immediately before closing by stable ID.
 */
internal object BrowserTabBatchPolicy {
    data class MultiClosePlan(
        val profileId: String,
        val context: String,
        val selectedIds: List<String>,
        val basisTabs: List<BrowserTabBatchItem>,
    )

    fun pruneSelection(selectedIds: Set<String>, visibleIds: List<String>, tabs: List<BrowserTabBatchItem>): Set<String> {
        val eligible = tabs.filterNot(BrowserTabBatchItem::pinned).map(BrowserTabBatchItem::id).toSet()
        return selectedIds.intersect(visibleIds.toSet()).intersect(eligible)
    }

    fun selectAllVisible(visibleIds: List<String>, tabs: List<BrowserTabBatchItem>): Set<String> {
        val eligible = tabs.filterNot(BrowserTabBatchItem::pinned).map(BrowserTabBatchItem::id).toSet()
        return visibleIds.filterTo(linkedSetOf()) { it in eligible }
    }

    fun planSelected(
        tabs: List<BrowserTabBatchItem>, selectedIds: Set<String>, profileId: String,
        context: String, privateMode: Boolean,
    ): MultiClosePlan? {
        if (privateMode || profileId.isBlank() || context.isBlank() || !validSnapshot(tabs)) return null
        val selected = tabs.filter { it.id in selectedIds && !it.pinned }.map(BrowserTabBatchItem::id)
        if (selected.isEmpty() || selected.size != selectedIds.size) return null
        return MultiClosePlan(profileId, context, selected, tabs.toList())
    }

    fun resolveSelected(
        plan: MultiClosePlan, tabs: List<BrowserTabBatchItem>, selectedIds: Set<String>,
        profileId: String, context: String, privateMode: Boolean,
    ): List<String>? {
        if (privateMode || profileId != plan.profileId || context != plan.context ||
            selectedIds != plan.selectedIds.toSet() || tabs != plan.basisTabs || !validSnapshot(tabs)) return null
        return plan.selectedIds.takeIf { ids ->
            ids.isNotEmpty() && ids.all { id -> tabs.any { it.id == id && !it.pinned } }
        }
    }

    fun closeOthers(
        tabs: List<BrowserTabBatchItem>,
        anchorId: String,
        activeTabId: String,
    ): BrowserTabBatchPlan? {
        if (!validSnapshot(tabs) || anchorId !in tabs.map(BrowserTabBatchItem::id) ||
            activeTabId !in tabs.map(BrowserTabBatchItem::id)
        ) return null
        val closing = tabs.filter { it.id != anchorId && !it.pinned }.map(BrowserTabBatchItem::id)
        return plan(BrowserTabBatchOperation.CLOSE_OTHERS, tabs, anchorId, activeTabId, closing, null)
    }

    fun closeToRight(
        tabs: List<BrowserTabBatchItem>,
        visualOrderIds: List<String>,
        anchorId: String,
        activeTabId: String,
        display: BrowserTabBatchDisplay,
    ): BrowserTabBatchPlan? {
        if (display != BrowserTabBatchDisplay.FLAT_UNFILTERED || !validSnapshot(tabs) ||
            !isCompleteOrder(tabs, visualOrderIds) || activeTabId !in tabs.map(BrowserTabBatchItem::id)
        ) return null
        val anchorIndex = visualOrderIds.indexOf(anchorId)
        if (anchorIndex < 0) return null
        val pinnedIds = tabs.asSequence().filter(BrowserTabBatchItem::pinned).map(BrowserTabBatchItem::id).toSet()
        val closing = visualOrderIds.drop(anchorIndex + 1).filterNot(pinnedIds::contains)
        return plan(
            BrowserTabBatchOperation.CLOSE_TO_RIGHT,
            tabs,
            anchorId,
            activeTabId,
            closing,
            visualOrderIds.toList(),
        )
    }

    /** Returns null when the plan is stale or targets are no longer safe to close. */
    fun resolve(
        plan: BrowserTabBatchPlan,
        currentTabs: List<BrowserTabBatchItem>,
        currentActiveTabId: String,
    ): List<String>? {
        if (!validSnapshot(currentTabs) || currentTabs != plan.basisTabs ||
            currentActiveTabId != plan.activeTabId || currentActiveTabId !in currentTabs.map(BrowserTabBatchItem::id) ||
            plan.anchorId !in currentTabs.map(BrowserTabBatchItem::id) || plan.closeTabIds.isEmpty()
        ) return null
        val expected = when (plan.operation) {
            BrowserTabBatchOperation.CLOSE_OTHERS -> closeOthers(currentTabs, plan.anchorId, currentActiveTabId)
                ?.closeTabIds
            BrowserTabBatchOperation.CLOSE_TO_RIGHT -> {
                val order = plan.visualOrderIds ?: return null
                closeToRight(
                    currentTabs, order, plan.anchorId, currentActiveTabId,
                    BrowserTabBatchDisplay.FLAT_UNFILTERED,
                )?.closeTabIds
            }
        }
        return plan.closeTabIds.takeIf { it == expected && it.none { id -> currentTabs.first { it.id == id }.pinned } }
    }

    private fun plan(
        operation: BrowserTabBatchOperation,
        tabs: List<BrowserTabBatchItem>,
        anchorId: String,
        activeTabId: String,
        closing: List<String>,
        visualOrderIds: List<String>?,
    ): BrowserTabBatchPlan? {
        if (closing.isEmpty()) return null
        return BrowserTabBatchPlan(
            operation = operation,
            anchorId = anchorId,
            activeTabId = activeTabId,
            closeTabIds = closing,
            requiresConfirmation = closing.size > 1 || activeTabId in closing,
            basisTabs = tabs.toList(),
            visualOrderIds = visualOrderIds,
        )
    }

    private fun validSnapshot(tabs: List<BrowserTabBatchItem>): Boolean =
        tabs.all { it.id.isNotBlank() } && tabs.map(BrowserTabBatchItem::id).distinct().size == tabs.size

    private fun isCompleteOrder(tabs: List<BrowserTabBatchItem>, visualOrderIds: List<String>): Boolean =
        visualOrderIds.size == tabs.size && visualOrderIds.distinct().size == visualOrderIds.size &&
            visualOrderIds.toSet() == tabs.map(BrowserTabBatchItem::id).toSet()
}
