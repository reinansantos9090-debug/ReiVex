package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardLayoutTest {
    private val ids = DashboardCard.entries

    @Test fun restoresKnownUniqueCardsAndAddsNewDefaults() {
        assertEquals(listOf(DashboardCard.PROJECTS, DashboardCard.DOWNLOADS, DashboardCard.ACTIVITY, DashboardCard.UPDATES, DashboardCard.GITHUB_COUNTS),
            DashboardLayout.decode("projects,bad,projects", "").order)
    }

    @Test fun publicGithubCardDoesNotChangeSavedLayoutOfOtherCards() {
        val restored = DashboardLayout.decode("updates,activity,projects,downloads", "activity,projects")
        assertEquals("updates,activity,projects,downloads,github_counts", restored.encodeOrder())
        assertEquals("activity,projects", restored.encodeHidden())
        assertTrue(restored.isVisible(DashboardCard.GITHUB_COUNTS))
        assertEquals("activity,projects,github_counts", restored.toggle(DashboardCard.GITHUB_COUNTS).encodeHidden())
    }

    @Test fun hidesWithoutRemovingOrderAndSupportsRestore() {
        val layout = DashboardLayout.decode("projects,downloads", "downloads")
        assertFalse(layout.isVisible(DashboardCard.DOWNLOADS))
        assertTrue(layout.isVisible(DashboardCard.PROJECTS))
        assertEquals(ids.toSet(), layout.order.toSet())
        assertTrue(layout.toggle(DashboardCard.DOWNLOADS).isVisible(DashboardCard.DOWNLOADS))
    }

    @Test fun moveIsBoundedAndPersists() {
        val layout = DashboardLayout.decode("", "").move(DashboardCard.PROJECTS, -1)
        assertEquals(DashboardCard.PROJECTS, layout.order.first())
        assertEquals(layout, layout.move(DashboardCard.PROJECTS, -1))
        assertEquals(layout, DashboardLayout.decode(layout.encodeOrder(), layout.encodeHidden()))
    }
}
