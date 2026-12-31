package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun homeHasOnlyFourAreas() {
        assertEquals(listOf(Destination.BROWSER, Destination.DOWNLOADS,
            Destination.FILES, Destination.SETTINGS), primaryRoutes)
        assertEquals(listOf("Navegador", "Downloads", "Arquivos", "Configurações"),
            primaryRoutes.map { it.label })
    }
    @Test fun retiredToolsRedirectToDownloads() {
        for (route in listOf(Destination.TOOLS, Destination.MORE, Destination.SCHEDULED,
            Destination.INTEGRITY, Destination.LINK_CHECK, Destination.MEDIA_CONVERSION,
            Destination.MEDIA_INSPECTION, Destination.TEXT_EDITOR, Destination.REMOTE_ZIP,
            Destination.WEBDAV_TOOL, Destination.SFTP_TOOL, Destination.FTPS_TOOL,
            Destination.ACTIVITY, Destination.DEVICES, Destination.DEVICE_PEER,
            Destination.PROJECTS, Destination.GITHUB, Destination.UPDATES)) {
            assertEquals(Destination.DOWNLOADS, visibleDownloadRoute(route))
            assertEquals(Destination.DOWNLOADS, selectedPrimaryRoute(route))
        }
    }
    @Test fun backReturnsToDownloadsOrSettings() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.BATCH, Destination.DOWNLOADS))
        assertEquals(Destination.DOWNLOADS, shellParentRoute(Destination.SETTINGS, Destination.DOWNLOADS))
    }
}
