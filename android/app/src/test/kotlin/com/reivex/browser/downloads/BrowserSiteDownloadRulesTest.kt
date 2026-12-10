package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSiteDownloadRulesTest {
    @Test fun onlyExactHttpsSourceOriginAndAuthorizedBrowserProfileParticipate() {
        assertEquals("https://files.example", siteTransferOrigin("https://FILES.example:443/file?token=ignored"))
        assertEquals("https://files.example:8443", siteTransferOrigin("https://files.example:8443/x"))
        assertNull(siteTransferOrigin("http://files.example/x"))
        assertNull(siteTransferOrigin("https://user:pass@files.example/x"))
        assertFalse(siteTransferApplies(false, "https://files.example/x", "https://files.example"))
        assertFalse(siteTransferApplies(true, "https://cdn.files.example/x", "https://files.example"))
        assertFalse(siteTransferApplies(true, "https://files.example:8443/x", "https://files.example"))
        assertTrue(siteTransferApplies(true, "https://files.example/x", "https://files.example"))
    }

    @Test fun magnetRuleDoesNotUseUnknownHttpOrTemporaryPrivateSource() {
        val origin = "https://files.example"
        val rule = BrowserSiteDownloadRule(blockMagnetHandoff = true)
        assertTrue(siteTransferBlocksMagnet(origin, origin, rule, privateMode = false))
        assertFalse(siteTransferBlocksMagnet(origin, origin, rule, privateMode = true))
        assertFalse(siteTransferBlocksMagnet("http://files.example", origin, rule, privateMode = false))
        assertFalse(siteTransferBlocksMagnet(null, origin, rule, privateMode = false))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
class BrowserSiteDownloadRulesStoreTest {
    @Test fun exactOriginRuleAndProtectedProxyAreNeverReusedByAnotherProfile() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val profiles = com.reivex.browser.profiles.BrowserProfileRepository(app)
        val profile = checkNotNull(profiles.create("Regra local")).workspaceKey
        val other = checkNotNull(profiles.create("Outro contexto")).workspaceKey
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = java.util.Base64.getEncoder().encodeToString(text.toByteArray())
            override fun decrypt(text: String) = String(java.util.Base64.getDecoder().decode(text))
        }
        val store = BrowserSiteDownloadRulesStore(app, codec)
        val origin = "https://files.example"
        val proxy = com.reivex.browser.proxy.DownloadProxyPolicy.parse("proxy.example", "8080", "named", "placeholder-secret")
        store.write(profile, origin, BrowserSiteDownloadRule(2, 128, "Synthetic Agent/1.0", null, true, proxy, true))

        assertEquals(setOf(origin), store.savedOrigins(profile))
        assertTrue(store.savedOrigins(other).isEmpty())
        assertNull(store.read(other, "$origin/download"))
        assertNull(store.read(profile, "https://cdn.files.example/x"))
        assertTrue(store.blocksMagnet(profile, "$origin/watch"))
        assertFalse(store.blocksMagnet(other, "$origin/watch"))
        val loaded = checkNotNull(store.read(profile, "$origin/download?signed=ignored"))
        assertEquals(2, loaded.connections)
        assertEquals(128, loaded.rateKiB)
        assertEquals("placeholder-secret", loaded.proxy?.password)
        assertTrue(loaded.omitProfileCookies)
        val raw = checkNotNull(BrowserCustomUserAgent.sessionPreferences(app, profile)).all.values.toString()
        assertFalse(raw.contains("placeholder-secret"))
        assertFalse(raw.contains("signed=ignored"))
    }
}
