package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTabReorderPolicyTest {
    @Test fun onlyFullNormalUngroupedUnpinnedViewCanReorder() {
        val plain = listOf(BrowserTabReorderItem("a"), BrowserTabReorderItem("b"))
        assertTrue(BrowserTabReorderPolicy.isAvailable(plain, false, "", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain.take(1), false, "", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain, true, "", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain, false, "query", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain, false, "", "group"))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain + BrowserTabReorderItem("pin", pinned = true), false, "", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(plain + BrowserTabReorderItem("grouped", groupId = "g"), false, "", null))
        assertFalse(BrowserTabReorderPolicy.isAvailable(listOf(BrowserTabReorderItem("a"), BrowserTabReorderItem("a")), false, "", null))
    }

    @Test fun moveUsesStableIdsAndReturnsExpectedNewOrder() {
        val expected = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "c", "b", "d"), BrowserTabReorderPolicy.move(expected, expected, "b", "c"))
        assertEquals(listOf("b", "c", "d", "a"), BrowserTabReorderPolicy.move(expected, expected, "a", "d"))
        assertEquals(listOf("a", "d", "b", "c"), BrowserTabReorderPolicy.move(expected, expected, "d", "b"))
        assertEquals(listOf("b", "a", "c", "d"), BrowserTabReorderPolicy.moveBy(expected, expected, "b", -1))
        assertEquals(listOf("a", "c", "b", "d"), BrowserTabReorderPolicy.moveBy(expected, expected, "b", 1))
    }

    @Test fun rejectsDuplicateMissingStaleAndNoOpMoves() {
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "a"), listOf("a", "a"), "a", "a"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("a", "b"), "missing", "b"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("a"), "a", "b"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("a", "a"), "a", "b"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("a", "b"), "a", "missing"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("b", "a"), "a", "b"))
        assertNull(BrowserTabReorderPolicy.move(listOf("a", "b"), listOf("a", "b"), "a", "a"))
        assertNull(BrowserTabReorderPolicy.moveBy(listOf("a", "b"), listOf("a", "b"), "a", -1))
        assertNull(BrowserTabReorderPolicy.moveBy(listOf("a", "b"), listOf("a", "b"), "b", 1))
    }

    private val grouped = listOf(
        BrowserTabReorderItem("a", groupId = "g"),
        BrowserTabReorderItem("pin", pinned = true, groupId = "g"),
        BrowserTabReorderItem("other", groupId = "other"),
        BrowserTabReorderItem("b", groupId = "g"),
        BrowserTabReorderItem("plain"),
        BrowserTabReorderItem("c", groupId = "g"),
    )

    private fun groupedOverview(tabs: List<BrowserTabReorderItem> = grouped, profile: String = "p",
        group: String? = "g", privateMode: Boolean = false, query: String = "",
    ) = BrowserTabReorderPolicy.capture(tabs, profile, privateMode, query, group)

    @Test fun groupMoveReusesOnlyUnpinnedSlotsEvenWhenOtherTabsAreInterleaved() {
        val current = checkNotNull(groupedOverview())
        assertEquals(listOf("a", "b", "c"), current.movableIds)
        assertEquals(listOf("b", "pin", "other", "c", "plain", "a"),
            BrowserTabReorderPolicy.resolve(current, current, "a", "c"))
        assertEquals("b", BrowserTabReorderPolicy.adjacentTarget(current, "a", 1))
        assertEquals("b", BrowserTabReorderPolicy.adjacentTarget(current, "c", -1))
        assertNull(BrowserTabReorderPolicy.adjacentTarget(current, "a", -1))
        assertNull(BrowserTabReorderPolicy.adjacentTarget(current, "pin", 1))
        assertNull(BrowserTabReorderPolicy.resolve(current, current, "a", "other"))
        assertNull(BrowserTabReorderPolicy.resolve(current, current, "a", "pin"))
    }

    @Test fun groupReorderRejectsStaleProfileMembershipPlacementAndOrder() {
        val expected = checkNotNull(groupedOverview())
        val stale = listOf(
            groupedOverview(profile = "different"),
            groupedOverview(group = null),
            groupedOverview(group = "missing"),
            groupedOverview(privateMode = true),
            groupedOverview(query = "query"),
            groupedOverview(tabs = grouped.dropLast(1)),
            groupedOverview(tabs = grouped.reversed()),
            groupedOverview(tabs = grouped.map { if (it.id == "b") it.copy(pinned = true) else it }),
            groupedOverview(tabs = grouped.map { if (it.id == "b") it.copy(groupId = "other") else it }),
        )
        stale.forEach { assertNull(BrowserTabReorderPolicy.resolve(expected, it, "a", "b")) }
    }
}
