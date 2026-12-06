package com.reivex.browser.ui.components

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Test

class LocalPairingQrTest {
    @Test fun roundTripPreservesFullPairingUrlAndVisualQuietZone() {
        val url = "http://192.168.1.28:51703/#uR10sCc0K5AHJibrtlMdEGnF"
        val matrix = requireNotNull(encodeLocalPairingQr(url))
        val scale = 5
        val side = matrix.width * scale
        assertEquals(matrix.width, matrix.height)
        for (y in 0..3) for (x in 0 until matrix.width) assertFalse(matrix.get(x, y))
        val pixels = IntArray(side * side) { index ->
            val x = (index % side) / scale
            val y = (index / side) / scale
            if (matrix.get(x, y)) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
        assertEquals(url, QRCodeReader().decode(image).text)
    }

    @Test fun invalidOrOversizedPairingDataIsNotEncoded() {
        assertNull(encodeLocalPairingQr(""))
        assertNull(encodeLocalPairingQr("http://x/?a=word\nmore"))
        assertNull(encodeLocalPairingQr("a".repeat(513)))
    }
}
