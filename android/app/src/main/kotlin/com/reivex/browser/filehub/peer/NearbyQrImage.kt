package com.reivex.browser.filehub.peer

import android.graphics.Bitmap
import android.graphics.Matrix
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/** The camera returns a preview bitmap; it is never saved or sent to a service. */
internal fun nearbyQrLink(bitmap: Bitmap): String? {
    if (bitmap.width !in 16..2048 || bitmap.height !in 16..2048) return null
    fun read(source: Bitmap): String? {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val plane = RGBLuminanceSource(source.width, source.height, pixels)
        return runCatching { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(plane))).text }.getOrNull()
    }
    val value = read(bitmap) ?: listOf(90f, 180f, 270f).firstNotNullOfOrNull { angle ->
        val image = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { setRotate(angle) }, false)
        try { read(image) } finally { if (image !== bitmap) image.recycle() }
    } ?: return null
    return value.takeIf { NearbyPeerAddress.parse(it, "") != null }
}
