package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Test

class ReiVexShellNavigationTest {
    @Test fun secondaryRoutesHighlightTheirPrimarySection() {
        assertEquals(Destination.HOME, selectedPrimaryRoute(Destination.HOME))
        assertEquals(Destination.HOME, selectedPrimaryRoute(Destination.CUSTOMIZE))
        assertEquals(Destination.PROJECTS, selectedPrimaryRoute(Destination.PROJECTS))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.SETTINGS))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.GITHUB))
        assertEquals(Destination.MORE, selectedPrimaryRoute(Destination.UPDATES))
    }

    @Test fun systemAndHeaderBackUseTheSameParentRules() {
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.BACKUP, false, Destination.HOME))
        assertEquals(Destination.PROJECTS, shellParentRoute(Destination.GITHUB, true, Destination.HOME))
        assertEquals(Destination.MORE, shellParentRoute(Destination.GITHUB, false, Destination.HOME))
        assertEquals(Destination.MORE, shellParentRoute(Destination.SEARCH, false, Destination.MORE))
        assertEquals(Destination.HOME, shellParentRoute(Destination.SEARCH, false, Destination.HOME))
        assertEquals(Destination.SETTINGS, shellParentRoute(Destination.UPDATES, false, Destination.HOME, Destination.SETTINGS))
        assertEquals(Destination.SEARCH, shellParentRoute(Destination.GITHUB, false, Destination.HOME, Destination.SEARCH))
    }
}
