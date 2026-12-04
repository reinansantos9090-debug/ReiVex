package com.reivex.browser.downloads

import android.app.Application
import com.reivex.browser.profiles.BrowserProfileRepository
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [35])
class DownloadProfileBindingTest {
    @Test fun namedCookieLookupNeverFallsBackToDefaultWhenCookieIsMissing() {
        val defaultLookups = AtomicInteger()
        val namedLookups = mutableListOf<Pair<String, String>>()
        val resolver = ProfileBoundCookieResolver(
            defaultCookie = { defaultLookups.incrementAndGet(); "wrong=default" },
            namedCookie = { profile, url -> namedLookups += profile to url; null },
        )
        val profile = "11111111-1111-1111-1111-111111111111"
        assertNull(resolver.cookie(profile, "https://cdn.example/path/video.m3u8"))
        assertEquals(listOf(profile to "https://cdn.example/path/video.m3u8"), namedLookups)
        assertEquals(0, defaultLookups.get())
    }

    @Test fun invalidOrTemporaryWorkspaceCannotReadDefaultCookies() {
        val defaultLookups = AtomicInteger()
        val resolver = ProfileBoundCookieResolver(
            defaultCookie = { defaultLookups.incrementAndGet(); "wrong=default" },
            namedCookie = { _, _ -> error("invalid workspace reached named lookup") },
        )
        assertThrows(DownloadSessionUnavailableException::class.java) {
            resolver.cookie("reivex-private-temporary", "https://example.test/file")
        }
        assertEquals(0, defaultLookups.get())
    }

    @Test fun boundStorageDropsEveryCallerCookieButKeepsProfileHeaders() {
        val source = linkedMapOf(
            "cOoKiE" to "other-profile=secret",
            "Authorization" to "Bearer profile-token",
            "Accept" to "video/*",
        )
        val stored = downloadHeadersForStorage(source, browserProfileBound = true)
        assertFalse(stored.keys.any { it.equals("Cookie", true) })
        assertEquals("Bearer profile-token", stored["Authorization"])
        assertEquals("video/*", stored["Accept"])
        assertEquals(source, downloadHeadersForStorage(source, browserProfileBound = false))
    }

    @Test fun malformedBoundSecretCannotDowngradeToDefaultAndLegacyStillReads() {
        assertThrows(DownloadSessionUnavailableException::class.java) {
            downloadSessionBinding(JSONObject().put("browserProfileBound", true))
        }
        assertThrows(DownloadSessionUnavailableException::class.java) {
            downloadSessionBinding(JSONObject().put("browserProfileBound", true).put("workspaceId", "missing"))
        }
        assertEquals(DownloadSessionBinding("default", false), downloadSessionBinding(JSONObject()))
    }

    @Test fun encryptedProfileBindingAndHeadersSurviveQueueResume() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, JvmDownloadCodec())
        val workspace = requireNotNull(BrowserProfileRepository(app).create("Teste isolado")).workspaceKey
        val item = store.enqueue(
            url = "https://example.test/media.mp4",
            name = "media.mp4",
            destination = "",
            expectedHash = "",
            hashType = "SHA-256",
            headers = mapOf("Cookie" to "other-profile=secret", "Authorization" to "Bearer same-profile"),
            initialPaused = true,
            sessionWorkspaceId = workspace,
        )
        assertFalse(item.json.getString("secret").contains("same-profile"))
        val saved = store.secret(item)
        assertFalse(saved.getJSONObject("headers").has("Cookie"))
        assertEquals("Bearer same-profile", saved.getJSONObject("headers").getString("Authorization"))
        assertEquals(DownloadSessionBinding(workspace, true), downloadSessionBinding(saved))

        store.control(item.id, "resume")
        val resumed = checkNotNull(store.get(item.id))
        assertEquals("QUEUED", resumed.state)
        assertEquals(DownloadSessionBinding(workspace, true), store.sessionBinding(resumed))
        assertEquals(0L, resumed.bytes) // A retry/resume retains the transfer row and session source.
    }

    @Test fun downloadSourceSignatureIsSeparatedByWorkspaceAndKeepsLegacyDefaultKey() {
        val url = "https://example.test/file"
        val profile = "11111111-1111-1111-1111-111111111111"
        assertEquals(DownloadStore.digest(url.toByteArray()), downloadSourceSignature(url, "default", false))
        assertNotEquals(downloadSourceSignature(url, "default", true), downloadSourceSignature(url, profile, true))
    }

    @Test fun boundHeadersNeverOverrideCookieOnAnyUrl() {
        val origin = URL("https://site.example/start")
        val headers = mapOf("Cookie" to "wrong=other-profile", "Authorization" to "Bearer origin")
        val sent = linkedMapOf<String, String>()
        DownloadHttp.applySessionHeaders(origin, URL("https://site.example/media/video.m3u8"), headers,
            redirectCookieProvider = { null }, put = { name, value -> sent[name] = value },
            browserProfileBound = true)
        assertFalse(sent.keys.any { it.equals("Cookie", true) })
        assertEquals("Bearer origin", sent["Authorization"])
    }
}

/** Same format and authenticated encryption, using an ephemeral JVM key instead of AndroidKeyStore. */
private class JvmDownloadCodec : DownloadSecretCodec {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    override fun decrypt(text: String): String {
        val data = Base64.getDecoder().decode(text)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return cipher.doFinal(data.copyOfRange(12, data.size)).toString(Charsets.UTF_8)
    }
}
