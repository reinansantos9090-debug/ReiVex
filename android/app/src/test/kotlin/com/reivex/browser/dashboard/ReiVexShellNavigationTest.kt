package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun primaryDestinationsBelongToDownloads() {
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.HOME))
        assertEquals(Destination.BROWSER, selectedPrimaryRoute(Destination.BROWSER))
        assertEquals(Destination.FILES, selectedPrimaryRoute(Destination.FILES))
        assertEquals(Destination.TRANSFER, selectedPrimaryRoute(Destination.TRANSFER))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.INTEGRITY))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.LINK_CHECK))
    }

    @Test fun retiredStateCannotReopenOldScreensAfterAnUpgrade() {
        for (route in listOf(Destination.PROJECTS, Destination.GITHUB, Destination.UPDATES, Destination.LEGACY)) {
            assertEquals(Destination.HOME, visibleDownloadRoute(route))
            assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(route))
        }
    }

    @Test fun backFromToolsReturnsToTheCallingScreen() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP))
        assertEquals(Destination.HOME, shellParentRoute(Destination.TRANSFER, Destination.HOME))
        assertEquals(Destination.MORE, shellParentRoute(Destination.LINK_CHECK, Destination.MORE))
        assertEquals(Destination.MORE, shellParentRoute(Destination.INTEGRITY, Destination.MORE))
    }
}
