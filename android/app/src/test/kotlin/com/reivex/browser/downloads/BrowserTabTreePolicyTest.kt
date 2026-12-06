package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabTreePolicyTest {
    private val policy = BrowserTabTreePolicy

    @Test
    fun openerChildrenAreStableAndGroupedUnderTheirLiveParent() {
        val layout = policy.arrange(
            liveTabIds = listOf("a", "b", "c", "d"),
            openerByTabId = mapOf("c" to "a", "b" to "a"),
        )
        assertTrue(layout.treeApplied)
        assertEquals(listOf("a", "b", "c", "d"), layout.entries.map { it.tabId })
        assertEquals(listOf(null, "a", "a", null), layout.entries.map { it.parentId })
        assertEquals(listOf(0, 1, 1, 0), layout.entries.map { it.depth })
    }

    @Test
    fun deletedUnknownAndSelfParentsAreFlattenedToRoots() {
        val layout = policy.arrange(
            listOf("a", "b", "c"),
            mapOf("a" to "removed", "b" to "b", "c" to "a"),
        )
        assertTrue(layout.treeApplied)
        // b stays a root, but a's valid child c is shown directly below a.
        assertEquals(listOf("a", "c", "b"), layout.entries.map { it.tabId })
        assertEquals(listOf(null, "a", null), layout.entries.map { it.parentId })
    }

    @Test
    fun closingParentLeavesChildAsRootWithoutHistoryInference() {
        val layout = policy.arrange(listOf("child", "sibling"), mapOf("child" to "closed-parent"))
        assertEquals(listOf("child", "sibling"), layout.entries.map { it.tabId })
        assertEquals(listOf(null, null), layout.entries.map { it.parentId })
        assertEquals(listOf(0, 0), layout.entries.map { it.depth })
    }

    @Test
    fun cycleEdgesAreDetachedAndOtherChildrenRemainGrouped() {
        val layout = policy.arrange(
            listOf("a", "b", "c"),
            mapOf("a" to "b", "b" to "a", "c" to "b"),
        )
        assertEquals(listOf("a", "b", "c"), layout.entries.map { it.tabId })
        assertEquals(listOf(null, null, "b"), layout.entries.map { it.parentId })
        assertEquals(listOf(0, 0, 1), layout.entries.map { it.depth })
    }

    @Test
    fun nestingIsCappedByFlatteningDeeperItems() {
        val ids = listOf("a", "b", "c", "d", "e", "f", "g")
        val openers = ids.drop(1).mapIndexed { index, id -> id to ids[index] }.toMap()
        val layout = policy.arrange(ids, openers, maxDepth = 2)
        assertEquals(listOf(0, 1, 2, 2, 2, 2, 2), layout.entries.map { it.depth })
        assertEquals(listOf(null, "a", "b", null, null, null, null), layout.entries.map { it.parentId })
    }

    @Test
    fun privateFilteredPinnedGroupedAndStaleOrganizationUseFlatOrder() {
        val ids = listOf("child", "parent", "other")
        val openers = mapOf("child" to "parent")
        val variants = listOf(
            policy.arrange(ids, openers, privateMode = true),
            policy.arrange(ids, openers, filtered = true),
            policy.arrange(ids, openers, hasPinnedOrGroupedTabs = true),
            policy.arrange(ids, openers, organizationStateMatchesLiveTabs = false),
        )
        variants.forEach { layout ->
            assertFalse(layout.treeApplied)
            assertEquals(ids, layout.entries.map { it.tabId })
            assertTrue(layout.entries.all { it.depth == 0 && it.parentId == null })
        }
    }

    @Test
    fun duplicateIdsAreDeduplicatedAndForceFlatPresentation() {
        val layout = policy.arrange(listOf("a", "b", "a", "c"), mapOf("b" to "a"))
        assertFalse(layout.treeApplied)
        assertEquals(listOf("a", "b", "c"), layout.entries.map { it.tabId })
    }

    @Test
    fun visibilityIsBoundedAndPreservesFlatInputOrder() {
        val ids = (0 until 30).map { "tab-$it" }
        val flat = policy.arrange(ids, emptyMap(), privateMode = true, maxVisible = 4)
        assertEquals(ids.take(4), flat.entries.map { it.tabId })
        assertTrue(policy.arrange(ids, emptyMap()).entries.size <= policy.MAX_VISIBLE_TABS)
        assertTrue(policy.arrange(ids, emptyMap(), maxVisible = Int.MAX_VALUE).entries.size <= policy.MAX_VISIBLE_TABS)
    }
}
