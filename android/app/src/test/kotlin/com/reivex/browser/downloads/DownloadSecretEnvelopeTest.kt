package com.reivex.browser.downloads

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** C-04: formato do envelope (parte pura; Keystore exige aparelho). */
class DownloadSecretEnvelopeTest {

    private val iv = ByteArray(12) { it.toByte() }
    private val ciphertext = ByteArray(16 + 5) { (it + 40).toByte() }

    @Test
    fun `v2 encode then parse round-trips iv and ciphertext`() {
        val encoded = DownloadSecretEnvelope.encodeV2(iv, ciphertext)
        val parsed = DownloadSecretEnvelope.parse(encoded, isV2 = true)
        assertTrue(parsed is DownloadSecretEnvelope.Parsed.V2)
        assertArrayEquals(iv, parsed.iv)
        assertArrayEquals(ciphertext, parsed.ciphertext)
    }

    @Test
    fun `legacy envelope without prefix still parses as v1`() {
        // Formato já gravado pelo codec atual: IV[12] || ciphertext+tag.
        val legacy = iv + ciphertext
        val parsed = DownloadSecretEnvelope.parse(legacy, isV2 = false)
        assertTrue(parsed is DownloadSecretEnvelope.Parsed.Legacy)
        assertArrayEquals(iv, parsed.iv)
        assertArrayEquals(ciphertext, parsed.ciphertext)
    }

    @Test
    fun `legacy iv starting with byte 2 is not mistaken for v2`() {
        val legacyIv = byteArrayOf(2) + ByteArray(11) { 7 }
        val parsed = DownloadSecretEnvelope.parse(legacyIv + ciphertext, isV2 = false)
        assertTrue(parsed is DownloadSecretEnvelope.Parsed.Legacy)
        assertArrayEquals(legacyIv, parsed.iv)
    }

    @Test
    fun `truncated ciphertext is rejected with typed error, not index crash`() {
        for (size in listOf(0, 1, 11, 12, 27)) {
            val error = assertThrows(SecretUnavailableException::class.java) {
                DownloadSecretEnvelope.parse(ByteArray(size), isV2 = false)
            }
            assertEquals(
                SecretUnavailableException.Reason.MALFORMED_CIPHERTEXT,
                error.reason,
            )
        }
        for (size in listOf(0, 2, 13, 29)) {
            assertThrows(SecretUnavailableException::class.java) {
                DownloadSecretEnvelope.parse(ByteArray(size), isV2 = true)
            }
        }
    }

    @Test
    fun `v2 with wrong version or iv length is rejected`() {
        val encoded = DownloadSecretEnvelope.encodeV2(iv, ciphertext)
        val wrongVersion = encoded.copyOf().also { it[0] = 3 }
        assertThrows(SecretUnavailableException::class.java) {
            DownloadSecretEnvelope.parse(wrongVersion, isV2 = true)
        }
        val wrongIvLength = encoded.copyOf().also { it[1] = 16 }
        assertThrows(SecretUnavailableException::class.java) {
            DownloadSecretEnvelope.parse(wrongIvLength, isV2 = true)
        }
    }

    @Test
    fun `empty plaintext envelope (iv plus tag only) is valid`() {
        val parsed = DownloadSecretEnvelope.parse(
            DownloadSecretEnvelope.encodeV2(iv, ByteArray(16)),
            isV2 = true,
        )
        assertEquals(16, parsed.ciphertext.size)
        val legacy = DownloadSecretEnvelope.parse(iv + ByteArray(16), isV2 = false)
        assertEquals(16, legacy.ciphertext.size)
    }
}
