package com.reivex.browser.downloads

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** A QR payload is only a suggestion. The caller must show explicit confirmation before opening. */
internal object BrowserQrReaderPolicy {
    const val MAX_TEXT_LENGTH = 2048
    private const val MAX_BITMAP_EDGE = 720

    fun decodeQr(bitmap: Bitmap): String? {
        var scaled: Bitmap? = null
        try {
            val largest = maxOf(bitmap.width, bitmap.height)
            val source = if (largest > MAX_BITMAP_EDGE) {
                val factor = MAX_BITMAP_EDGE.toFloat() / largest
                Bitmap.createScaledBitmap(bitmap, (bitmap.width * factor).toInt().coerceAtLeast(1),
                    (bitmap.height * factor).toInt().coerceAtLeast(1), false).also { scaled = it }
            } else bitmap
            val width = source.width
            val height = source.height
            if (width <= 0 || height <= 0 || width.toLong() * height > MAX_BITMAP_EDGE.toLong() * MAX_BITMAP_EDGE) return null
            val pixels = IntArray(width * height)
            source.getPixels(pixels, 0, width, 0, 0, width, height)
            val reader = MultiFormatReader()
            reader.setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            val text = reader.decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))).text
            return text.takeIf { it.length <= MAX_TEXT_LENGTH }
        } catch (_: Exception) {
            return null
        } finally {
            scaled?.takeIf { it !== bitmap && !it.isRecycled }?.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun webAddress(raw: String?): String? {
        if (raw.isNullOrEmpty() || raw.length > MAX_TEXT_LENGTH || raw.any(Char::isISOControl) ||
            raw.any { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }) return null
        val uri = runCatching { java.net.URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme !in setOf("http", "https") || !uri.isAbsolute || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || (uri.port != -1 && uri.port !in 1..65535) ||
            uri.rawAuthority?.endsWith(':') == true) return null
        return raw
    }

    fun origin(raw: String): String? = webAddress(raw)?.let { value ->
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return@let null
        val scheme = uri.scheme?.lowercase() ?: return@let null
        buildString {
            append(scheme).append("://").append(uri.host.lowercase())
            if (uri.port >= 0 && uri.port != if (scheme == "https") 443 else 80) append(':').append(uri.port)
        }
    }
}
