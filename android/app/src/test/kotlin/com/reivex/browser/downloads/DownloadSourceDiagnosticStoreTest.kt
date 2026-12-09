package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadSourceDiagnosticStoreTest {
    @Test fun replacingUrlUpdatesOnlyTheCurrentDomainAndClearsTheOldRedirectEvidence() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val item = store.enqueue("https://old.example/video.bin", "video.bin", "", "", "SHA-256",
            emptyMap(), initialPaused = true, recordQueueActivity = false)
        assertEquals("old.example", item.json.getString("sourceHost"))
        store.mutate(item.id) {
            it.put("effectiveHost", "prior-cdn.example").put(DOWNLOAD_LAST_DNS_STAGE, "AFTER_REDIRECT")
        }

        store.updateSource(item.id, "https://new.example/video.bin?signature=fixture-private",
            mapOf("Authorization" to "Bearer fixture-private"), "", "SHA-256", "")
        val renewed = checkNotNull(store.get(item.id))

        assertEquals("new.example", renewed.json.getString("sourceHost"))
        assertFalse(renewed.json.has("effectiveHost"))
        assertFalse(renewed.json.has(DOWNLOAD_LAST_DNS_STAGE))
        val report = DownloadDiagnosticReport.render(renewed.json)
        for (privateValue in listOf("old.example", "new.example", "prior-cdn.example", "fixture-private", "Authorization")) {
            assertFalse(report.contains(privateValue))
        }
    }
}
