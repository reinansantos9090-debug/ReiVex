package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun toolAndSettingsTabsReplaceQueueAndMoreWithoutChangingOtherPositions() {
        assertEquals(listOf(Destination.DOWNLOADS, Destination.BROWSER, Destination.TOOLS,
            Destination.FILES, Destination.SETTINGS), primaryRoutes)
        assertEquals(listOf("Downloads", "Navegador", "Ferramentas", "Arquivos", "Configurações"),
            primaryRoutes.map { it.label })
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.HOME))
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.DOWNLOADS))
        assertEquals(Destination.BROWSER, selectedPrimaryRoute(Destination.BROWSER))
        assertEquals(Destination.FILES, selectedPrimaryRoute(Destination.FILES))
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.TRANSFER))
        assertEquals(Destination.SETTINGS, selectedPrimaryRoute(Destination.BATCH, Destination.SETTINGS))
        assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(Destination.BATCH, Destination.DOWNLOADS))
        assertEquals(Destination.TOOLS, visibleDownloadRoute(Destination.MORE))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.INTEGRITY))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.LINK_CHECK))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.SCHEDULED))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.DEVICES))
    }

    @Test fun retiredStateCannotReopenOldScreensAfterAnUpgrade() {
        for (route in listOf(Destination.PROJECTS, Destination.GITHUB, Destination.UPDATES, Destination.LEGACY)) {
            assertEquals(Destination.DOWNLOADS, visibleDownloadRoute(route))
            assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(route))
        }
    }

    @Test fun backFromToolsReturnsToTheCallingScreen() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.TRANSFER, Destination.HOME))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.BATCH, Destination.DOWNLOADS))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.SETTINGS, Destination.DOWNLOADS))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.TOOLS))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.LINK_CHECK, Destination.MORE))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.MEDIA_CONVERSION))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.MEDIA_INSPECTION))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.MEDIA_INSPECTION))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.MEDIA_CONVERSION))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.TEXT_EDITOR))
        assertEquals(Destination.TOOLS, selectedPrimaryRoute(Destination.TEXT_EDITOR))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.INTEGRITY, Destination.MORE))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.SCHEDULED, Destination.MORE))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.DEVICES, Destination.MORE))
        assertEquals(Destination.TOOLS, shellParentRoute(Destination.DEVICES))
        assertEquals(Destination.DEVICES, shellParentRoute(Destination.DEVICE_PEER, Destination.DEVICES))
    }

    @Test fun settingsToolBackChainReturnsToTheOriginalSettingsEntry() {
        val entry = Destination.TOOLS
        val settings = Destination.SETTINGS
        for (tool in listOf(Destination.ACTIVITY, Destination.BACKUP, Destination.BATCH,
                Destination.LINK_CHECK, Destination.INTEGRITY, Destination.SCHEDULED, Destination.DEVICES)) {
            assertEquals(settings, shellParentRoute(tool, settings))
        }
        assertEquals(Destination.DEVICES, shellParentRoute(Destination.DEVICE_PEER, settings))
        assertEquals(entry, shellParentRoute(settings, entry))
    }
}
