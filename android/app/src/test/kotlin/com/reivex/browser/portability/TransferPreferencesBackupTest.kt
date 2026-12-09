package com.reivex.browser.portability

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class TransferPreferencesBackupTest {
    @Test fun roundTripsOnlyReviewedSettings() {
        val encoded = TransferPreferencesBackup.encode(mapOf(
            "downloads.connections" to "8", "token" to "secret", "downloads.default_destination" to "content://private",
        ))
        val text = encoded.toString(Charsets.UTF_8)
        assertFalse(text.contains("secret"))
        assertFalse(text.contains("content://"))
        val decoded = TransferPreferencesBackup.decode(encoded.inputStream())
        assertEquals("8", decoded["downloads.connections"])
        assertEquals("2", decoded["downloads.parallel"])
        assertEquals(TransferPreferencesBackup.settings.map { it.key }.toSet(), decoded.keys)
    }

    @Test fun roundTripsFiveSimultaneousDownloadsWithoutAcceptingSix() {
        fun roundTrip(limit: String): String? {
            val encoded = TransferPreferencesBackup.encode(mapOf("downloads.parallel" to limit))
            return TransferPreferencesBackup.decode(encoded.inputStream())["downloads.parallel"]
        }
        assertEquals("5", roundTrip("5"))
        assertEquals("2", roundTrip("6"))
    }

    @Test fun rejectsBadChecksumUnknownKeysAndOversizeInput() {
        val good = TransferPreferencesBackup.encode(emptyMap()).toString(Charsets.UTF_8)
        fun rejects(obj: JSONObject) {
            assertTrue(runCatching { TransferPreferencesBackup.decode(obj.toString().byteInputStream()) }.isFailure)
        }
        rejects(JSONObject(good).put("sha256", "00"))
        rejects(JSONObject(good).put("version", 2))
        rejects(JSONObject(good).apply { getJSONObject("parameters").put("auth", "secret") })
        rejects(JSONObject(good).apply { getJSONObject("parameters").put("downloads.connections", 8) })
        assertTrue(runCatching { TransferPreferencesBackup.decode(ByteArray(8193).inputStream()) }.isFailure)
    }
}
