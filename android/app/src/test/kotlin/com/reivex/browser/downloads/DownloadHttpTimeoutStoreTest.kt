package com.reivex.browser.downloads

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadHttpTimeoutStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val codec = object : DownloadSecretCodec {
        override fun encrypt(text: String) = "test:" + text
        override fun decrypt(text: String) = text.removePrefix("test:")
    }

    @Test fun persistedEditAndResetPreservePartialCooldownAndCopySettings() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val initial = store.enqueue("https://example.org/asset.bin", "asset.bin", "", "", "SHA-256", emptyMap(),
            initialPaused = true, recordQueueActivity = false)
        val held = store.mutate(initial.id) {
            it.put("bytes", 812L).put("generation", 3L).put("validator", "\"original\"")
                .put("attempts", 3).put("nextAttempt", Long.MAX_VALUE).put(DOWNLOAD_SERVER_RETRY_UNTIL, Long.MAX_VALUE)
        }
        val selected = store.reviewIndividualHttpTimeouts(held)
        val overrides = DownloadHttpTimeoutOverrides(2, 30)
        store.setIndividualHttpTimeouts(selected, overrides)
        val reopened = DownloadStore(context, codec)
        val updated = requireNotNull(reopened.get(initial.id))
        assertEquals(overrides, DownloadHttpTimeoutOverrides.readFrom(updated.json))
        assertEquals("PAUSED", updated.state)
        assertEquals(812L, updated.bytes)
        assertEquals(3L, updated.generation)
        assertEquals("\"original\"", updated.json.optString("validator"))
        assertEquals(3, updated.json.optInt("attempts"))
        assertEquals(Long.MAX_VALUE, updated.json.optLong("nextAttempt"))
        assertEquals(Long.MAX_VALUE, updated.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL))
        assertThrows(IllegalArgumentException::class.java) {
            reopened.setIndividualHttpTimeouts(selected, DownloadHttpTimeoutOverrides(3, 30))
        }

        val noCooldown = reopened.mutate(initial.id) {
            it.remove(DOWNLOAD_SERVER_RETRY_UNTIL)
            it.put("nextAttempt", 0L)
        }
        val copy = reopened.duplicatePaused(noCooldown)
        assertEquals(overrides, DownloadHttpTimeoutOverrides.readFrom(copy.json))
        assertEquals(0L, copy.bytes)
        reopened.setIndividualHttpTimeouts(noCooldown, DownloadHttpTimeoutOverrides.Default)
        val reset = requireNotNull(reopened.get(initial.id))
        assertEquals(DownloadHttpTimeoutOverrides.Default, DownloadHttpTimeoutOverrides.readFrom(reset.json))
        assertFalse(reset.json.has("httpConnectTimeoutSeconds"))
        assertFalse(reset.json.has("httpReadTimeoutSeconds"))
        assertEquals(overrides, DownloadHttpTimeoutOverrides.readFrom(requireNotNull(reopened.get(copy.id)).json))
    }

    @Test fun refusesAdaptiveAndLegacyMetalinkAndStaleGeneration() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        val source = "https://example.org/metalink-file.bin"
        val mirror = store.enqueue(source, "metalink-file.bin", "", "a".repeat(64), "SHA-256", emptyMap(),
            metalinkSources = listOf(source), recordQueueActivity = false)
        val old = store.mutate(mirror.id) { it.remove(DOWNLOAD_TIMEOUTS_OTHER_SOURCE) }
        assertThrows(IllegalArgumentException::class.java) { store.reviewIndividualHttpTimeouts(old) }
        val dash = store.enqueue("https://example.org/Live.MPD?version=1", "Live", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        assertFalse(dash.json.canEditOrdinaryHttpTimeouts())
        assertThrows(IllegalArgumentException::class.java) { store.reviewIndividualHttpTimeouts(dash) }
        val regular = store.enqueue("https://example.org/file.bin", "file.bin", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        val reviewed = store.reviewIndividualHttpTimeouts(regular)
        store.mutate(regular.id) { it.put("generation", 1L) }
        assertThrows(IllegalArgumentException::class.java) {
            store.setIndividualHttpTimeouts(reviewed, DownloadHttpTimeoutOverrides(readSeconds = 10))
        }
        store.mutate(regular.id) { it.put("state", "DOWNLOADING") }
        assertThrows(IllegalArgumentException::class.java) {
            store.reviewIndividualHttpTimeouts(requireNotNull(store.get(regular.id)))
        }
    }

    @Test fun invalidLegacyFieldsDoNotAffectEitherDefaultAndSettingsAreBounded() {
        val invalid = JSONObject().put("httpConnectTimeoutSeconds", 4_294_967_297L).put("httpReadTimeoutSeconds", "3")
        assertEquals(20_000, DownloadHttpTimeoutOverrides.readFrom(invalid).connectMillis)
        assertEquals(25_000, DownloadHttpTimeoutOverrides.readFrom(invalid).readMillis)
        assertEquals(20_000, DownloadHttpTimeoutOverrides(readSeconds = 1).connectMillis)
        assertEquals(1_000, DownloadHttpTimeoutOverrides(readSeconds = 1).readMillis)
        assertThrows(IllegalArgumentException::class.java) { DownloadHttpTimeoutOverrides(connectSeconds = 0) }
        assertThrows(IllegalArgumentException::class.java) { DownloadHttpTimeoutOverrides(readSeconds = 31) }
    }
}
