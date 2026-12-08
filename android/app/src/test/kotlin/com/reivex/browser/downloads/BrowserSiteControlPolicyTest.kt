package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSiteControlPolicyTest {
    private val site = "https://example.org"
    private val all = BrowserSiteControlRules(true, true, true)
    private val defaults = BrowserSiteControlRules()

    @Test fun rulesMatchExactHttpsOriginsAndReuseExistingImagePreferences() {
        val prefs = BrowserSiteControlPreferences(imageOrigins = setOf(site))
        assertEquals(BrowserSiteControlRules(blockImages = true), prefs.forOrigin("$site/b"))
        val saved = checkNotNull(prefs.set("https://Example.org:443/a", all))
        assertEquals(all, saved.forOrigin("$site/a?x=1#part"))
        for (url in listOf("http://example.org", "https://a.example.org", "$site:8443", "https://user@example.org")) {
            assertEquals(defaults, saved.forOrigin(url))
        }
        val withPort = checkNotNull(saved.set("$site:8443/a", BrowserSiteControlRules(blockJavaScript = true)))
        assertEquals(BrowserSiteControlRules(blockJavaScript = true), withPort.forOrigin("$site:8443/b"))
        assertEquals(all, withPort.forOrigin(site))
    }

    @Test fun resetRemovesOnlySelectedOriginAndLeavesDesktopAndTextScalePreferencesSeparate() {
        val other = "$site:8443"
        val desktop = BrowserSitePreferences.set(emptySet(), site, BrowserSiteDisplayMode.DESKTOP)
        val text = BrowserSitePreferences.setTextScale(emptySet(), site, 130)
        val saved = BrowserSiteControlPreferences().set(site, all)!!.set(other, all)!!
        val reset = checkNotNull(saved.set("$site/a", defaults))
        assertEquals(defaults, reset.forOrigin(site))
        assertEquals(all, reset.forOrigin(other))
        assertEquals(setOf(other), reset.imageOrigins)
        assertEquals(BrowserSiteDisplayMode.DESKTOP, BrowserSitePreferences.forOrigin(desktop, site))
        assertEquals(130, BrowserSitePreferences.explicitTextScale(text, site))
    }

    @Test fun malformedOriginsAndAFullStoreCannotPartiallySaveRules() {
        val full = (1..BrowserSitePreferences.MAX_SITES).map { "https://host$it.example" }.toSet()
        val prefs = BrowserSiteControlPreferences(thirdPartyCookieOrigins = full)
        assertNull(prefs.set(site, all))
        assertEquals(defaults, prefs.forOrigin(site))
        assertNull(prefs.set("http://example.org", all))
        assertEquals(
            setOf(site, "$site:8443"),
            BrowserSitePreferences.canonicalizeRestrictedOrigins(
                setOf(site, "$site:8443", "$site:443", "$site/path", "https://Example.org", "http://example.org"),
            ),
        )
    }

    @Test fun regularDefaultsAndProfileWideCookieBlockArePreserved() {
        val normalView = BrowserSiteControlPolicy()
        val prefs = BrowserSiteControlPreferences()
        assertEquals(defaults, normalView.forMainFrame(site, true, prefs, false))
        assertEquals(
            BrowserSiteControlRules(blockThirdPartyCookies = true),
            normalView.forMainFrame(site, true, prefs, true),
        )
        assertFalse(normalView.acceptsThirdPartyCookies(true))
        assertTrue(normalView.acceptsThirdPartyCookies(false))
    }

    @Test fun ignoresPrivateViewsSubframesAndNonGetRequestsWithoutChangingState() {
        val view = BrowserSiteControlPolicy()
        val prefs = checkNotNull(BrowserSiteControlPreferences().set(site, all))
        assertNull(view.forMainFrame(site, false, prefs, false))
        assertNull(view.forWebViewRequest(site, true, "GET", false, prefs, false))
        assertNull(view.forWebViewRequest(site, false, "GET", true, prefs, false))
        assertNull(view.forWebViewRequest(site, true, "POST", true, prefs, false))
        assertEquals(defaults, view.forMainFrame("$site:8443", true, prefs, false))
        assertTrue(view.acceptsThirdPartyCookies(false))
    }

    @Test fun explicitLoadsAndRedirectsCanTightenButNeverRelaxTheSameView() {
        val next = "$site:8443"
        val prefs = BrowserSiteControlPreferences(
            javaScriptOrigins = setOf(site),
            imageOrigins = setOf(next),
            thirdPartyCookieOrigins = setOf(next),
        )
        val view = BrowserSiteControlPolicy()
        assertEquals(BrowserSiteControlRules(blockJavaScript = true), view.forMainFrame(site, true, prefs, false))
        assertEquals(all, view.forWebViewRequest(next, true, "GET", true, prefs, false))
        assertEquals(all, view.forWebViewRequest("https://elsewhere.example", true, "GET", true, prefs, false))
        assertEquals(all, view.forMainFrame("http://example.org", true, prefs, false))
        assertFalse(view.acceptsThirdPartyCookies(false))

        val reset = checkNotNull(prefs.set(site, defaults))
        assertEquals(all, view.forMainFrame(site, true, reset, false))
        assertEquals(defaults, BrowserSiteControlPolicy().forMainFrame(site, true, reset, false))
    }

    @Test fun popupCookiePolicyAppliesSiteAndProfileRulesBeforeVerification() {
        val normal = BrowserSiteControlPolicy()
        assertNull(normal.popupCookieAcceptance(false, false))
        assertEquals(true, normal.popupCookieAcceptance(false, true))
        assertEquals(false, normal.popupCookieAcceptance(true, false))
        assertEquals(false, normal.popupCookieAcceptance(true, true))

        val restricted = BrowserSiteControlPolicy()
        val prefs = BrowserSiteControlPreferences(thirdPartyCookieOrigins = setOf(site))
        restricted.forMainFrame(site, true, prefs, false)
        assertEquals(false, restricted.popupCookieAcceptance(false, false))
        assertEquals(false, restricted.popupCookieAcceptance(false, true))
    }
}
