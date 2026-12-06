package com.reivex.browser.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SmartDownloadClipboardTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val clipboard get() = requireNotNull(app.getSystemService(ClipboardManager::class.java))
    private lateinit var smart: SmartDownloadClipboard

    @Before fun setUp() {
        smart = SmartDownloadClipboard(app)
        smart.setEnabled(false)
    }

    @After fun reset() {
        smart.setEnabled(false)
        clipboard.clearPrimaryClip()
    }

    @Test fun requiresOptInAndFocusThenCanSuggestASignedLink() {
        val url = "https://downloads.example.org/movie.mp4?signature=DoNotRewrite"
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", url))
        assertNull(smart.suggestion(hasFocus = true))
        smart.setEnabled(true)
        assertNull(smart.suggestion(hasFocus = false))
        assertEquals(url, smart.suggestion(hasFocus = true))
        smart.handled(url)
        assertNull(SmartDownloadClipboard(app).suggestion(hasFocus = true))
        val newUrl = "https://downloads.example.org/new-file.zip"
        clipboard.setPrimaryClip(ClipData.newPlainText("Link", newUrl))
        assertEquals(newUrl, smart.suggestion(hasFocus = true))
    }

    @Test fun ignoresSensitiveClipsAndNeverCoercesUriItems() {
        smart.setEnabled(true)
        val url = "https://downloads.example.org/private-file.zip"
        val clip = ClipData.newPlainText("Link", url)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(clip)
        assertNull(smart.suggestion(hasFocus = true))
        clipboard.setPrimaryClip(ClipData.newRawUri("URI", android.net.Uri.parse(url)))
        assertNull(smart.suggestion(hasFocus = true))
    }
}
