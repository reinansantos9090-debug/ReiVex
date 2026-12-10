package com.reivex.browser.downloads

import android.app.Application
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [35])
class DownloadExternalSessionIsolationTest {
    @Test fun externalRequestNeverReadsBrowserCookieStoreOnInitialOrRedirectedHost() {
        val app = RuntimeEnvironment.getApplication()
        val origin = URL("https://origin.example/file")
        val cdn = URL("https://cdn.example/direct")
        var allocations = 0
        val cookies = isolatedDownloadCookieProvider(true) {
            allocations++
            val forbiddenFallback: DownloadCookieProvider = { _ -> "browser=session" }
            forbiddenFallback
        }
        val provided = mapOf("User-Agent" to "ExternalClient")
        val initial = DownloadSessionHeaders.resolve(app, origin.toString(), provided, cookies)
        assertFalse(initial.keys.any { it.equals("Cookie", true) })
        val redirected = mutableMapOf<String, String>()
        DownloadHttp.applySessionHeaders(origin, cdn, initial, cookies, { key, value -> redirected[key] = value })
        assertFalse(redirected.keys.any { it.equals("Cookie", true) })
        assertEquals("ExternalClient", redirected["User-Agent"])
        assertEquals(0, allocations)
    }

    @Test fun explicitExternalHeadersStayOnSameOrigin() {
        val app = RuntimeEnvironment.getApplication()
        val origin = URL("https://origin.example/file")
        val initial = DownloadSessionHeaders.resolve(app, origin.toString(), mapOf(
            "Cookie" to "explicit=external",
            "Authorization" to "Bearer supplied",
            "User-Agent" to "ExternalClient",
        ), isolatedDownloadCookieProvider(true) { error("Browser cookie provider must not be opened") })
        val sameOrigin = mutableMapOf<String, String>()
        val redirected = mutableMapOf<String, String>()
        val cookies = isolatedDownloadCookieProvider(true) { error("Browser cookie provider must not be opened") }
        DownloadHttp.applySessionHeaders(origin, URL("https://origin.example/path/file"), initial, cookies, { key, value -> sameOrigin[key] = value })
        DownloadHttp.applySessionHeaders(origin, URL("https://cdn.example/path/file"), initial, cookies, { key, value -> redirected[key] = value })
        assertEquals("explicit=external", sameOrigin["Cookie"])
        assertEquals("Bearer supplied", sameOrigin["Authorization"])
        assertNull(redirected["Cookie"])
        assertNull(redirected["Authorization"])
    }

    @Test fun explicitAndLegacyProvenanceKeepBrowserBoundPathsSeparate() {
        assertTrue(hasIsolatedDownloadSession(JSONObject().put(DOWNLOAD_EXTERNAL_SESSION_ISOLATED, true)))
        assertTrue(hasIsolatedDownloadSession(JSONObject(), legacyExternalInitialGet = true))
        assertFalse(hasIsolatedDownloadSession(JSONObject()))
        assertFalse(hasIsolatedDownloadSession(
            JSONObject().put(DOWNLOAD_EXTERNAL_SESSION_ISOLATED, true).put("browserProfileBound", true),
            legacyExternalInitialGet = true,
        ))
        val regular = isolatedDownloadCookieProvider(false) { { _ -> "browser=existing" } }
        assertEquals("browser=existing", regular("https://origin.example/file"))
    }

    @Test fun upgradedUnstartedRowKeepsExternalProvenanceAndExplicitSenderHeaders() = runBlocking {
        val store = store()
        val original = store.enqueue(
            "https://origin.example/external.bin", "external.bin", "", "", "SHA-256",
            mapOf("Cookie" to "old=user-typed"), recordQueueActivity = false,
        )
        val upgraded = store.enqueue(
            "https://origin.example/external.bin", "same.bin", "", "", "SHA-256",
            mapOf("User-Agent" to "ExternalClient"), recordQueueActivity = false, externalInitialGet = true,
        )
        assertEquals(original.id, upgraded.id)
        assertEquals("QUEUED", upgraded.state)
        assertTrue(store.sessionBinding(upgraded).externalSessionIsolated)
        val headers = store.secret(upgraded).getJSONObject("headers")
        assertFalse(headers.has("Cookie"))
        assertEquals("ExternalClient", headers.getString("User-Agent"))
        assertTrue(store.secret(upgraded).getBoolean(DOWNLOAD_EXTERNAL_SESSION_ISOLATED))
    }

    @Test fun legacyExternalRowStaysIsolatedAfterChangingItsSource() = runBlocking {
        val store = store()
        val item = store.enqueue(
            "https://origin.example/old.bin", "old.bin", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false, initialPaused = true, externalInitialGet = true,
        )
        val oldPayload = store.secret(item).apply { remove(DOWNLOAD_EXTERNAL_SESSION_ISOLATED) }
        val legacy = store.mutate(item.id) { it.put("secret", oldPayload.toString()) }
        assertTrue(store.sessionBinding(legacy).externalSessionIsolated)
        store.updateSource(item.id, "https://origin.example/new.bin", emptyMap(), "", "SHA-256", "", selectedTask = legacy)
        val updated = checkNotNull(store.get(item.id))
        assertFalse(updated.json.has(DOWNLOAD_EXTERNAL_INITIAL_GET))
        assertTrue(store.sessionBinding(updated).externalSessionIsolated)
        assertTrue(store.secret(updated).getBoolean(DOWNLOAD_EXTERNAL_SESSION_ISOLATED))
    }

    private fun store(): DownloadStore = DownloadStore(RuntimeEnvironment.getApplication(), object : DownloadSecretCodec {
        override fun encrypt(text: String) = text
        override fun decrypt(text: String) = text
    })
}
