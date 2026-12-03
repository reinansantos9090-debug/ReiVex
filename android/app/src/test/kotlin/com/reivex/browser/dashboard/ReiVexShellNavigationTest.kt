package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun secondaryRoutesHighlightTheirPrimarySection() {
        assertEquals(Destination.HOME, selectedPrimaryRoute(Destination.HOME))
        assertEquals(Destination.FILES, selectedPrimaryRoute(Destination.FILES))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.CUSTOMIZE))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.PROJECTS))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.SETTINGS))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.GITHUB))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.UPDATES))
    }

    @Test fun systemAndHeaderBackUseTheSameParentRules() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP, false, Destination.HOME))
        assertEquals(Destination.PROJECTS, shellParentRoute(Destination.GITHUB, true, Destination.HOME))
        assertEquals(Destination.LEGACY, shellParentRoute(Destination.GITHUB, false, Destination.HOME))
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.LEGACY, false, Destination.HOME))
        assertEquals(Destination.LEGACY_DASHBOARD, shellParentRoute(Destination.CUSTOMIZE, false, Destination.HOME))
        assertEquals(Destination.HOME, shellParentRoute(Destination.TRANSFER, false, Destination.HOME, Destination.HOME))
        assertEquals(Destination.MORE, shellParentRoute(Destination.SEARCH, false, Destination.MORE))
        assertEquals(Destination.HOME, shellParentRoute(Destination.SEARCH, false, Destination.HOME))
        assertEquals(Destination.LEGACY, shellParentRoute(Destination.UPDATES, false, Destination.HOME))
        assertEquals(Destination.SEARCH, shellParentRoute(Destination.GITHUB, false, Destination.HOME, Destination.SEARCH))
    }
}
