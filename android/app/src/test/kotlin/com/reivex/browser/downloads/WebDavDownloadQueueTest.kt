package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WebDavDownloadQueueTest {
    @Test fun webDavSourceIsBoundToItsSessionAndSecretsStayInTheQueueCodec() = runBlocking {
        val fakeCodec = object : DownloadSecretCodec {
            private val records = mutableMapOf<String, String>()
            override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
            override fun decrypt(text: String) = checkNotNull(records[text])
        }
        val store = DownloadStore(RuntimeEnvironment.getApplication(), fakeCodec)
        val scope = UUID.randomUUID().toString()
        val url = "https://dav.example/private/report.pdf"
        val credentials = mapOf("Authorization" to "Basic ZGVtbzp0ZXN0")
        suspend fun enqueue(session: String) = store.enqueue(url, "report.pdf", "", "", "SHA-256",
            credentials, preserveExisting = true, webDavScope = session)
        val first = enqueue(scope)
        assertTrue(first.json.optBoolean(DOWNLOAD_WEBDAV_SOURCE))
        assertEquals(first.id, enqueue(scope).id)
        assertNotEquals(first.id, enqueue(UUID.randomUUID().toString()).id)
        assertNull(store.existingForUrl(url))
        assertFalse(first.json.toString().contains("ZGVtbzp0ZXN0"))
        assertFalse(first.json.toString().contains("/private/"))
        assertFalse(first.json.toString().contains(scope))
        assertEquals(credentials["Authorization"],
            store.secret(first).getJSONObject("headers").getString("Authorization"))
        assertFalse(downloadCopyEligibleState(first.json))
        assertTrue(runCatching {
            store.enqueue("http://dav.example/report.pdf", "report.pdf", "", "", "SHA-256",
                credentials, webDavScope = scope)
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            store.enqueue(url, "report.pdf", "", "", "SHA-256",
                mapOf("Cookie" to "session=wrong"), webDavScope = scope)
        }.exceptionOrNull() is IllegalArgumentException)
    }
}
