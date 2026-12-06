package com.reivex.browser.downloads

import android.speech.tts.Voice
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserReaderSpeechTest {
    @Test fun chunksRespectAndroidLimitAndPreserveAllText() {
        val source = ("A sentence with words and punctuation. ").repeat(80)

        val chunks = BrowserReaderSpeechPolicy.chunks(source, 47)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 47 })
        assertEquals(source, chunks.joinToString(""))
    }

    @Test fun chunksLongUnbrokenTextAtHardLimitAndHandlesEmptyText() {
        val source = "x".repeat(20)

        assertEquals(listOf("xxxxx", "xxxxx", "xxxxx", "xxxxx"), BrowserReaderSpeechPolicy.chunks(source, 5))
        assertTrue(BrowserReaderSpeechPolicy.chunks("", 5).isEmpty())
    }

    @Test fun choosesOnlyLocalVoiceAndPrefersDeviceLanguage() {
        val networkVoice = Voice("network", Locale.US, 300, 300, true, emptySet())
        val otherLocal = Voice("other-local", Locale.FRANCE, 300, 300, false, emptySet())
        val preferredLocal = Voice("preferred-local", Locale.US, 300, 300, false, emptySet())

        assertEquals(
            preferredLocal,
            BrowserReaderSpeechPolicy.chooseLocalVoice(
                listOf(networkVoice, otherLocal, preferredLocal),
                Locale.US,
            ),
        )
        assertNull(BrowserReaderSpeechPolicy.chooseLocalVoice(listOf(networkVoice), Locale.US))
        assertFalse(preferredLocal.isNetworkConnectionRequired)
        assertNotNull(BrowserReaderSpeechPolicy.chooseLocalVoice(listOf(otherLocal), Locale.US))
    }
}
