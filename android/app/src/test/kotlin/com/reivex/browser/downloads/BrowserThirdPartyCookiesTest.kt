package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class BrowserThirdPartyCookiesTest {
    @Test fun keepsTheExistingNormalDefaults() {
        assertTrue(BrowserThirdPartyCookies.pageAcceptance(false))
        assertNull(BrowserThirdPartyCookies.popupAcceptance(false, false))
        assertEquals(true, BrowserThirdPartyCookies.popupAcceptance(false, true))
    }

    @Test fun optingInBlocksThirdPartyCookiesInPageAndPopups() {
        assertFalse(BrowserThirdPartyCookies.pageAcceptance(true))
        assertEquals(false, BrowserThirdPartyCookies.popupAcceptance(true, false))
        assertEquals(false, BrowserThirdPartyCookies.popupAcceptance(true, true))
    }
}
