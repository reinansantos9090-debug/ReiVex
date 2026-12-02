package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardLayoutTest {
    private val ids = DashboardCard.entries

    @Test fun restoresKnownUniqueCardsAndAddsNewDefaults() {
        assertEquals(listOf(DashboardCard.PROJECTS, DashboardCard.DOWNLOADS, DashboardCard.ACTIVITY, DashboardCard.UPDATES),
            DashboardLayout.decode("projects,bad,projects", "").order)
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
