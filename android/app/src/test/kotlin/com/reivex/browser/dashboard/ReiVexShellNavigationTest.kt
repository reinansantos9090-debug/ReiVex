package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun primaryDestinationsBelongToDownloads() {
        assertNull(selectedPrimaryRoute(Destination.HOME))
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.DOWNLOADS))
        assertEquals(Destination.BROWSER, selectedPrimaryRoute(Destination.BROWSER))
        assertEquals(Destination.FILES, selectedPrimaryRoute(Destination.FILES))
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.TRANSFER))
        assertEquals(Destination.DOWNLOADS, visibleDownloadRoute(Destination.TRANSFER))
        assertEquals(listOf(Destination.DOWNLOADS, Destination.BROWSER, Destination.SCHEDULED,
            Destination.FILES, Destination.MORE), primaryRoutes)
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.INTEGRITY))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.LINK_CHECK))
        assertEquals(Destination.SCHEDULED, selectedPrimaryRoute(Destination.SCHEDULED))
    }

    @Test fun retiredStateCannotReopenOldScreensAfterAnUpgrade() {
        for (route in listOf(Destination.PROJECTS, Destination.GITHUB, Destination.UPDATES, Destination.LEGACY)) {
            assertEquals(Destination.HOME, visibleDownloadRoute(route))
            assertNull(selectedPrimaryRoute(route))
        }
    }

    @Test fun backFromToolsReturnsToTheCallingScreen() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP))
        assertEquals(Destination.HOME, shellParentRoute(Destination.TRANSFER, Destination.HOME))
        assertEquals(Destination.MORE, shellParentRoute(Destination.LINK_CHECK, Destination.MORE))
        assertEquals(Destination.MORE, shellParentRoute(Destination.INTEGRITY, Destination.MORE))
        assertEquals(Destination.HOME, shellParentRoute(Destination.SCHEDULED, Destination.MORE))
    }
}
