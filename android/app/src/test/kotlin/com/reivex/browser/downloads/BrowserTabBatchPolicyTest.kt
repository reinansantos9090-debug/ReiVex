package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabBatchPolicyTest {
    @Test fun selectedBatchClosesOnlyVisibleSelectedNonPinnedAndRevalidatesScope() {
        val tabs = listOf(BrowserTabBatchItem("a", false), BrowserTabBatchItem("pin", true), BrowserTabBatchItem("b", false))
        val selected = setOf("a", "b")
        val plan = BrowserTabBatchPolicy.planSelected(tabs, selected, "profile-1", "query:all", false)!!
        assertEquals(listOf("a", "b"), BrowserTabBatchPolicy.resolveSelected(
            plan, tabs, selected, "profile-1", "query:all", false,
        ))
        assertNull(BrowserTabBatchPolicy.resolveSelected(plan, tabs, selected, "profile-2", "query:all", false))
        assertNull(BrowserTabBatchPolicy.resolveSelected(plan, tabs, selected, "profile-1", "query:new", false))
        assertNull(BrowserTabBatchPolicy.resolveSelected(plan, tabs, selected, "profile-1", "query:all", true))
        assertNull(BrowserTabBatchPolicy.resolveSelected(plan, tabs, setOf("a"), "profile-1", "query:all", false))
        assertNull(BrowserTabBatchPolicy.planSelected(tabs, setOf("pin"), "profile-1", "all", false))
    }

    @Test fun selectionPruningAndSelectAllRespectVisibilityAndPins() {
        val tabs = listOf(BrowserTabBatchItem("a", false), BrowserTabBatchItem("hidden", false), BrowserTabBatchItem("pin", true))
        assertEquals(setOf("a"), BrowserTabBatchPolicy.pruneSelection(setOf("a", "hidden", "pin"), listOf("a", "pin"), tabs))
        assertEquals(setOf("a"), BrowserTabBatchPolicy.selectAllVisible(listOf("a", "pin"), tabs))
    }

    @Test fun closeOthersUsesAllNormalTabsButNeverAnchorOrPins() {
        val tabs = listOf(
            BrowserTabBatchItem("anchor", pinned = false),
            BrowserTabBatchItem("hidden-by-search", pinned = false),
            BrowserTabBatchItem("pinned-a", pinned = true),
            BrowserTabBatchItem("active", pinned = false),
            BrowserTabBatchItem("pinned-b", pinned = true),
        )

        val plan = BrowserTabBatchPolicy.closeOthers(tabs, anchorId = "anchor", activeTabId = "active")!!

        assertEquals(listOf("hidden-by-search", "active"), plan.closeTabIds)
        assertTrue(plan.requiresConfirmation)
        assertEquals(plan.closeTabIds, BrowserTabBatchPolicy.resolve(plan, tabs, "active"))
    }

    @Test fun closeRightUsesSuppliedVisualOrderAndSkipsPinnedTabs() {
        val underlying = listOf(
            BrowserTabBatchItem("a", false),
            BrowserTabBatchItem("b", false),
            BrowserTabBatchItem("pin", true),
            BrowserTabBatchItem("c", false),
        )
        // The overview displays pins first; right means right in that unfiltered visual order.
        val visualOrder = listOf("pin", "a", "b", "c")

        val plan = BrowserTabBatchPolicy.closeToRight(
            underlying, visualOrder, anchorId = "a", activeTabId = "c",
            display = BrowserTabBatchDisplay.FLAT_UNFILTERED,
        )!!

        assertEquals(listOf("b", "c"), plan.closeTabIds)
        assertTrue(plan.requiresConfirmation) // the current tab c would close
        assertEquals(plan.closeTabIds, BrowserTabBatchPolicy.resolve(plan, underlying, "c"))
    }

    @Test fun closeRightIsUnavailableForGroupedFilteredOrIncompleteVisibleLists() {
        val tabs = listOf(BrowserTabBatchItem("a", false), BrowserTabBatchItem("b", false))

        assertNull(BrowserTabBatchPolicy.closeToRight(
            tabs, listOf("a", "b"), "a", "a", BrowserTabBatchDisplay.FILTERED_OR_GROUPED,
        ))
        // A supposedly flat list that omits hidden tabs is also ambiguous and rejected.
        assertNull(BrowserTabBatchPolicy.closeToRight(
            tabs, listOf("a"), "a", "a", BrowserTabBatchDisplay.FLAT_UNFILTERED,
        ))
    }

    @Test fun confirmationIsRequiredOnlyForMultipleTargetsOrTheActiveTab() {
        val oneBackground = listOf(BrowserTabBatchItem("keep", false), BrowserTabBatchItem("other", false))
        val single = BrowserTabBatchPolicy.closeOthers(oneBackground, "keep", "keep")!!
        assertEquals(listOf("other"), single.closeTabIds)
        assertFalse(single.requiresConfirmation)

        val oneActive = listOf(BrowserTabBatchItem("keep", false), BrowserTabBatchItem("active", false))
        assertTrue(BrowserTabBatchPolicy.closeOthers(oneActive, "keep", "active")!!.requiresConfirmation)

        val multipleBackground = oneBackground + BrowserTabBatchItem("third", false)
        assertTrue(BrowserTabBatchPolicy.closeOthers(multipleBackground, "keep", "keep")!!.requiresConfirmation)
    }

    @Test fun missingActiveTabOrAnchorProducesNoPlan() {
        val tabs = listOf(BrowserTabBatchItem("a", false), BrowserTabBatchItem("b", false))

        assertNull(BrowserTabBatchPolicy.closeOthers(tabs, "a", "stale-active"))
        assertNull(BrowserTabBatchPolicy.closeOthers(tabs, "stale-anchor", "a"))
        assertNull(BrowserTabBatchPolicy.closeToRight(
            tabs, listOf("a", "b"), "a", "stale-active", BrowserTabBatchDisplay.FLAT_UNFILTERED,
        ))
        assertNull(BrowserTabBatchPolicy.closeOthers(listOf(BrowserTabBatchItem("only", true)), "only", "only"))
    }

    @Test fun confirmationPlanIsRejectedIfSelectionTabsOrPinStateChanged() {
        val original = listOf(
            BrowserTabBatchItem("anchor", false),
            BrowserTabBatchItem("active", false),
            BrowserTabBatchItem("other", false),
        )
        val plan = BrowserTabBatchPolicy.closeOthers(original, "anchor", "active")!!

        assertNull(BrowserTabBatchPolicy.resolve(plan, original, "other"))
        assertNull(BrowserTabBatchPolicy.resolve(plan, original.dropLast(1), "active"))
        val nowPinned = original.map { if (it.id == "other") it.copy(pinned = true) else it }
        assertNull(BrowserTabBatchPolicy.resolve(plan, nowPinned, "active"))
    }

    @Test fun emptyBatchIsANoop() {
        val tabs = listOf(BrowserTabBatchItem("anchor", false), BrowserTabBatchItem("pin", true))
        assertNull(BrowserTabBatchPolicy.closeOthers(tabs, "anchor", "anchor"))
        assertNull(BrowserTabBatchPolicy.closeToRight(
            tabs, listOf("anchor", "pin"), "pin", "anchor", BrowserTabBatchDisplay.FLAT_UNFILTERED,
        ))
    }
}
