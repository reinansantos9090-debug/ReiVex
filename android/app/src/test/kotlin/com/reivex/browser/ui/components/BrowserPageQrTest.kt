package com.reivex.browser.ui.components

import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageQrTest {
    @Test fun acceptsOnlyCredentialFreeHttpsUrlWithoutChangingItsExactText() {
        val exact = "https://example.com/a%2Fb?q=One%20Two#section"

        assertTrue(BrowserPageQrPolicy.isValidHttpsUrl(exact))
        assertTrue(BrowserPageQrPolicy.canReveal(exact, privateMode = false))
        assertFalse(BrowserPageQrPolicy.canReveal(exact, privateMode = true))
        assertEquals(exact, decode(BrowserPageQrPolicy.encode(exact)))
    }

    @Test fun rejectsNonHttpsMalformedCredentialedAndOverlongAddresses() {
        listOf(
            "",
            "http://example.com/page",
            "file:///tmp/page",
            "https:///missing-host",
            "https://user@example.com/page",
            "https://user:password@example.com/page",
            "https://example.com/has space",
            "https://example.com:65536/recurso",
            "https://example.com/\u0000control",
            "https://example.com/\u0085control",
            "https://example.com/" + "x".repeat(BrowserPageQrPolicy.MAX_URL_LENGTH),
        ).forEach { assertFalse("Unexpectedly accepted: $it", BrowserPageQrPolicy.isValidHttpsUrl(it)) }
    }

    @Test fun encodesUnicodeUrlExactlyWithUtf8() {
        val exact = "https://example.com/café?q=東京"

        assertTrue(BrowserPageQrPolicy.isValidHttpsUrl(exact))
        assertEquals(exact, decode(BrowserPageQrPolicy.encode(exact)))
    }

    @Test fun matrixFitsStandardDensityAndRequestCannotOutliveItsPage() {
        val url = "https://example.com/page"
        val matrix = requireNotNull(BrowserPageQrPolicy.encode(url))
        assertTrue(matrix.width < 240)
        val request = BrowserPageQrRequest("tab", "profile", 3, url)
        assertTrue(request.isCurrent("tab", "profile", 3, url, true))
        assertFalse(request.isCurrent("another", "profile", 3, url, true))
        assertFalse(request.isCurrent("tab", "another", 3, url, true))
        assertFalse(request.isCurrent("tab", "profile", 4, url, true))
        assertFalse(request.isCurrent("tab", "profile", 3, "$url#changed", true))
        assertFalse(request.isCurrent("tab", "profile", 3, url, false))
    }

    private fun decode(matrix: com.google.zxing.common.BitMatrix?): String {
        assertNotNull("Expected QR matrix", matrix)
        matrix!!
        val scale = 4
        val width = matrix.width * scale
        val height = matrix.height * scale
        val pixels = IntArray(width * height) { index ->
            if (matrix.get((index % width) / scale, (index / width) / scale)) 0xff000000.toInt() else -1
        }
        val source = RGBLuminanceSource(width, height, pixels)
        return MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    }
}
