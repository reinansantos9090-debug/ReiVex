package com.reivex.browser.editor

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal class PlainTextValidationException(val reason: Reason) : Exception() {
    enum class Reason { TOO_LARGE, INVALID_UTF8, ENCODING }
}

internal data class DecodedPlainText(val text: String, val newline: String, val hasBom: Boolean)

internal object PlainTextValidation {
    private val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    fun decode(bytes: ByteArray, maxBytes: Int = 512 * 1024): DecodedPlainText {
        if (bytes.size > maxBytes) throw PlainTextValidationException(PlainTextValidationException.Reason.TOO_LARGE)
        val hasBom = bytes.size >= bom.size && bom.indices.all { bytes[it] == bom[it] }
        val start = if (hasBom) bom.size else 0
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (_: CharacterCodingException) {
            throw PlainTextValidationException(PlainTextValidationException.Reason.INVALID_UTF8)
        }
        val newline = when {
            text.contains("\r\n") -> "\r\n"
            text.contains('\n') -> "\n"
            text.contains('\r') -> "\r"
            else -> "\n"
        }
        return DecodedPlainText(text, newline, hasBom)
    }

    fun encode(text: String, newline: String, hasBom: Boolean, maxBytes: Int = 512 * 1024): ByteArray {
        val normalizedNewline = when (newline) { "\r\n", "\r" -> newline; else -> "\n" }
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            .replace("\n", normalizedNewline)
        val encoded = try {
            val buffer = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(normalized))
            ByteArray(buffer.remaining()).also(buffer::get)
        } catch (_: CharacterCodingException) {
            throw PlainTextValidationException(PlainTextValidationException.Reason.ENCODING)
        }
        val resultSize = encoded.size + if (hasBom) bom.size else 0
        if (resultSize > maxBytes) throw PlainTextValidationException(PlainTextValidationException.Reason.TOO_LARGE)
        return if (hasBom) bom + encoded else encoded
    }

    fun editedCopyName(sourceName: String): String {
        val safe = sourceName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it == '\u0000' || it.isISOControl() }
            .take(120).ifBlank { "arquivo.txt" }
        val dot = safe.lastIndexOf('.')
        return if (dot > 0) safe.substring(0, dot) + ".editado" + safe.substring(dot)
        else "$safe.editado.txt"
    }
}
