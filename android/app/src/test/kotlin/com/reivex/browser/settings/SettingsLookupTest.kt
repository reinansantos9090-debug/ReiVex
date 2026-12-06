package com.reivex.browser.settings

import org.junit.Assert.*
import org.junit.Test

class SettingsLookupTest {
    @Test fun ignoresAccentsCaseAndOrderButRequiresAllTerms() {
        assertTrue(settingsLookupMatches(" CONEXÕES   vpn ", "VPN e conexoes de rede"))
        assertFalse(settingsLookupMatches("vpn legendas", "Somente VPN para redes"))
        assertFalse(settingsLookupMatches("   ", "Sobre"))
    }
}
