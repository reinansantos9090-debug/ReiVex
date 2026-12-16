package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserWebViewDiagnosticsTest {
    @Test fun completeIsolationAndPurgeAllowOnlyTemporaryFirstPartyCookies() {
        val snapshot = BrowserWebViewDiagnosticsSnapshot.fromCapabilities("123.4", 35, true, true)
        assertTrue(snapshot.namedProfileIsolation)
        assertTrue(snapshot.completeProfileDeletion)
        assertTrue(snapshot.privateFirstPartyCookies)
        assertFalse(snapshot.privateThirdPartyCookies)
        assertTrue(snapshot.normalThirdPartyCookies)
    }

    @Test fun missingEitherProfileIsolationOrCompletePurgeDisablesPrivateCookies() {
        val noProfiles = BrowserWebViewDiagnosticsSnapshot.fromCapabilities("unknown", 24, false, true)
        val noPurge = BrowserWebViewDiagnosticsSnapshot.fromCapabilities("unknown", 34, true, false)
        val oldApi = BrowserWebViewDiagnosticsSnapshot.fromCapabilities("unknown", 27, true, true)
        assertFalse(noProfiles.completeProfileDeletion)
        assertFalse(noProfiles.privateFirstPartyCookies)
        assertFalse(noPurge.completeProfileDeletion)
        assertFalse(noPurge.privateFirstPartyCookies)
        assertFalse(oldApi.namedProfileIsolation)
        assertFalse(oldApi.privateFirstPartyCookies)
    }

    @Test fun snapshotContainsOnlyCapabilityAndRuntimeVersionFacts() {
        val snapshot = BrowserWebViewDiagnosticsSnapshot.fromCapabilities("release", 34, true, true)
        assertEquals("release", snapshot.webViewRelease)
        assertEquals(34, snapshot.androidApi)
        assertEquals("HTTPS preferido; HTTP com aviso e confirmação quando aplicável", snapshot.privateNavigationPolicy)
        assertTrue(snapshot.nativeFullscreen)
        assertFalse(snapshot.smartMediaCapture)
    }

    @Test fun smartMediaCaptureRequiresBothWebViewFeatures() {
        val available = BrowserWebViewDiagnosticsSnapshot.fromCapabilities(
            "release", 35, true, true, mediaMessageListener = true, documentStartScript = true,
        )
        val missingBridge = BrowserWebViewDiagnosticsSnapshot.fromCapabilities(
            "release", 35, true, true, mediaMessageListener = false, documentStartScript = true,
        )
        val missingScript = BrowserWebViewDiagnosticsSnapshot.fromCapabilities(
            "release", 35, true, true, mediaMessageListener = true, documentStartScript = false,
        )
        assertTrue(available.smartMediaCapture)
        assertFalse(missingBridge.smartMediaCapture)
        assertFalse(missingScript.smartMediaCapture)
    }
}
