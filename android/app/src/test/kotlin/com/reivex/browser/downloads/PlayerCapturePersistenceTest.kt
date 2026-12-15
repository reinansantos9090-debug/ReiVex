package com.reivex.browser.downloads

import android.app.Application
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PlayerCapturePersistenceTest {
    private val codec = object : DownloadSecretCodec {
        private val records = ConcurrentHashMap<String, String>()
        override fun encrypt(text: String) = UUID.randomUUID().toString().also { records[it] = text }
        override fun decrypt(text: String) = checkNotNull(records[text])
    }

    @Test fun enqueuedCaptureKeepsValidatedMeasurementsWithoutPersistingSignedUrls() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        val sourceUrl = "https://cdn.example/episode.mp4?token=private-signed-token"
        val pageUrl = "https://player.example/watch?id=episode"
        val capture = PlayerMediaCandidate(
            url = sourceUrl,
            page = pageUrl,
            frame = "main-frame",
            duration = 1440.0,
            width = 1920,
            height = 1080,
            renderedWidth = 640.0,
            renderedHeight = 360.0,
            source = "video",
        )

        val item = store.enqueue(
            url = sourceUrl,
            name = "episode.mp4",
            destination = "",
            expectedHash = "",
            hashType = "SHA-256",
            headers = emptyMap(),
            playerCapture = capture.evidence(),
        )
        val stored = item.json.getJSONObject("playerCapture")

        assertFalse(stored.has("url"))
        assertFalse(stored.has("page"))
        val evidence = requireNotNull(PlayerMediaCandidate.parseStoredEvidence(stored))
        assertEquals(1440.0, evidence.duration, 0.0)
        assertEquals(1920, evidence.width)
        assertEquals(1080, evidence.height)

        // The original signed request remains in the encrypted request payload,
        // not in the public queue JSON or the URL-free capture evidence.
        assertEquals(sourceUrl, store.secret(item).getString("url"))
        assertFalse(item.json.toString().contains("private-signed-token"))
    }

    @Test fun matchingHlsPlaylistDoesNotApproveTheCaptureBeforeLocalMediaValidation() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        val store = DownloadStore(app, codec)
        val sourceUrl = "https://cdn.example/episode.m3u8?token=private-signed-token"
        val capture = PlayerMediaCandidate(
            url = sourceUrl,
            page = "https://player.example/watch",
            frame = "main-frame",
            duration = 1440.0,
            width = 1920,
            height = 1080,
            renderedWidth = 640.0,
            renderedHeight = 360.0,
            source = "hls",
        )
        val item = store.enqueue(
            url = sourceUrl,
            name = "episode.ts",
            destination = "",
            expectedHash = "",
            hashType = "SHA-256",
            headers = emptyMap(),
            playerCapture = capture.evidence(),
            hlsHint = true,
        )

        DownloadCaptureGuard.approveHls(app, store, item.id, 1440.0)

        val after = requireNotNull(store.get(item.id))
        assertFalse(after.json.optBoolean("captureApproved"))
        assertEquals(1440.0, after.json.getDouble("capturePlaylistDuration"), 0.0)
        assertNotNull(PlayerMediaCandidate.parseStoredEvidence(after.json.getJSONObject("playerCapture")))
    }
}
