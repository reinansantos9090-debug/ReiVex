package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageDarkeningTest {
    private val allow = BrowserPageDarkening.Mode.ALLOW_ALGORITHMIC_DARKENING
    private val respect = BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM

    @Test fun missingAndUnknownPreferenceKeepTheOriginalRendering() {
        assertEquals(BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM, BrowserPageDarkening.modeFrom(null))
        assertEquals(BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM, BrowserPageDarkening.modeFrom("unknown"))
        assertEquals(BrowserPageDarkening.Mode.ALLOW_ALGORITHMIC_DARKENING,
            BrowserPageDarkening.modeFrom("ALLOW_ALGORITHMIC_DARKENING"))
    }

    @Test
    fun allowOnlyMeansMayRunWhenWebViewThemeIsDark() {
        val dark = BrowserPageDarkening.decide(allow, true, 33, webViewThemeIsDark = true)
        assertEquals(BrowserPageDarkening.Availability.AVAILABLE, dark.availability)
        assertEquals(true, dark.settingValue)
        assertTrue(dark.algorithmicDarkeningMayRun)

        val light = BrowserPageDarkening.decide(allow, true, 36, webViewThemeIsDark = false)
        assertEquals(true, light.settingValue)
        assertFalse(light.algorithmicDarkeningMayRun)
    }

    @Test
    fun respectModeExplicitlyDisallowsAlgorithmicDarkeningButKeepsThemeContext() {
        val policy = BrowserPageDarkening.decide(respect, true, 36, webViewThemeIsDark = true)
        assertEquals(false, policy.settingValue)
        assertFalse(policy.algorithmicDarkeningMayRun)
        assertTrue(policy.webViewThemeIsDark!!)
    }

    @Test
    fun providerAndTargetSdkFailuresAreDistinctFromSelectedMode() {
        val noProvider = BrowserPageDarkening.decide(allow, false, 36, true)
        assertEquals(allow, noProvider.selectedMode)
        assertEquals(BrowserPageDarkening.Availability.WEBVIEW_UNSUPPORTED, noProvider.availability)
        assertNull(noProvider.settingValue)
        assertFalse(noProvider.algorithmicDarkeningMayRun)

        val oldTarget = BrowserPageDarkening.decide(allow, true, 32, true)
        assertEquals(BrowserPageDarkening.Availability.TARGET_SDK_UNSUPPORTED, oldTarget.availability)
        assertTrue(oldTarget.providerSupported!!)
        assertNull(oldTarget.settingValue)
    }

    @Test
    fun privateModeDoesNotExposeCapabilitiesOrApplySetting() {
        val policy = BrowserPageDarkening.decide(allow, true, 36, true, privateMode = true)
        assertEquals(BrowserPageDarkening.Availability.PRIVATE_MODE, policy.availability)
        assertNull(policy.providerSupported)
        assertNull(policy.webViewThemeIsDark)
        assertNull(policy.settingValue)
        assertFalse(policy.algorithmicDarkeningMayRun)
    }

    @Test
    fun targetSdkBoundaryMatchesAndroid13() {
        assertFalse(BrowserPageDarkening.decide(allow, true, 32, true).targetSdkSupported)
        assertTrue(BrowserPageDarkening.decide(allow, true, 33, true).targetSdkSupported)
    }
}
