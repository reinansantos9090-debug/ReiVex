package com.reivex.browser.ui.components

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** Device-to-device visual encoding. Nothing is sent to a QR service or written to disk. */
internal fun encodeLocalPairingQr(value: String): BitMatrix? {
    if (value.length !in 1..512 || value.any { it !in '!'..'~' }) return null
    return QRCodeWriter().encode(
        value, BarcodeFormat.QR_CODE, 1, 1, mapOf(
            EncodeHintType.MARGIN to 4,
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        ),
    )
}
