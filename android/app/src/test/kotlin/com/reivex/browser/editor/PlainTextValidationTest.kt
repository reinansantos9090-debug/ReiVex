package com.reivex.browser.editor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.StandardCharsets

class PlainTextValidationTest {
    @Test fun readsUtf8AndDetectsBomAndCrLf() {
        val payload = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "olá\r\nlinha".toByteArray()
        val decoded = PlainTextValidation.decode(payload)
        assertEquals("olá\r\nlinha", decoded.text)
        assertEquals("\r\n", decoded.newline)
        assertEquals(true, decoded.hasBom)
        assertArrayEquals(payload, PlainTextValidation.encode(decoded.text, decoded.newline, decoded.hasBom))
    }

    @Test fun preservesLfAndCrPolicies() {
        assertEquals("\n", PlainTextValidation.decode("a\nb".toByteArray()).newline)
        assertEquals("\r", PlainTextValidation.decode("a\rb".toByteArray()).newline)
        assertEquals("a\r\nb", String(PlainTextValidation.encode("a\nb", "\r\n", false), StandardCharsets.UTF_8))
    }

    @Test fun rejectsMalformedUtf8() {
        assertEquals(
            PlainTextValidationException.Reason.INVALID_UTF8,
            assertThrows(PlainTextValidationException::class.java) {
                PlainTextValidation.decode(byteArrayOf(0xC3.toByte(), 0x28))
            }.reason,
        )
    }

    @Test fun rejectsOversizedInputAndOutput() {
        assertEquals(
            PlainTextValidationException.Reason.TOO_LARGE,
            assertThrows(PlainTextValidationException::class.java) {
                PlainTextValidation.decode(ByteArray(5), maxBytes = 4)
            }.reason,
        )
        assertEquals(
            PlainTextValidationException.Reason.TOO_LARGE,
            assertThrows(PlainTextValidationException::class.java) {
                PlainTextValidation.encode("12345", "\n", false, maxBytes = 4)
            }.reason,
        )
    }

    @Test fun suggestsAnEditedCopyNameWithoutChangingExtension() {
        assertEquals("nota.editado.txt", PlainTextValidation.editedCopyName("nota.txt"))
        assertEquals("arquivo.editado.txt", PlainTextValidation.editedCopyName("arquivo"))
    }

    @Test fun crlfAndBomCountTowardUtf8Limit() {
        val draft = "á\n".repeat(131_072)
        assertEquals(512 * 1024, PlainTextValidation.encode(draft, "\r\n", false).size)
        try {
            PlainTextValidation.encode(draft, "\r\n", true)
            throw AssertionError("Expected the BOM to exceed 512 KiB")
        } catch (error: PlainTextValidationException) {
            assertEquals(PlainTextValidationException.Reason.TOO_LARGE, error.reason)
        }
    }
}
