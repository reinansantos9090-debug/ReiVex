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
        assertEquals(Destination.TRANSFER, selectedPrimaryRoute(Destination.TRANSFER))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.INTEGRITY))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.LINK_CHECK))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.SCHEDULED))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.DEVICES))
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
        assertEquals(Destination.MORE, shellParentRoute(Destination.SCHEDULED, Destination.MORE))
        assertEquals(Destination.MORE, shellParentRoute(Destination.DEVICES, Destination.MORE))
        assertEquals(Destination.MORE, shellParentRoute(Destination.DEVICES))
        assertEquals(Destination.DEVICES, shellParentRoute(Destination.DEVICE_PEER, Destination.DEVICES))
    }

    @Test fun settingsToolBackChainReturnsToTheOriginalSettingsEntry() {
        val entry = Destination.MORE
        val settings = Destination.SETTINGS
        for (tool in listOf(Destination.ACTIVITY, Destination.BACKUP, Destination.BATCH,
                Destination.LINK_CHECK, Destination.INTEGRITY, Destination.SCHEDULED, Destination.DEVICES)) {
            assertEquals(settings, shellParentRoute(tool, settings))
        }
        assertEquals(Destination.DEVICES, shellParentRoute(Destination.DEVICE_PEER, settings))
        assertEquals(entry, shellParentRoute(settings, entry))
    }
}
