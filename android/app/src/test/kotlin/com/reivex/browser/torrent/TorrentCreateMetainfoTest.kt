package com.reivex.browser.torrent

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class TorrentCreateMetainfoTest {
    @Test fun onePieceUsesCanonicalInfoAndItsExactBytesForInfoHash() {
        val content = "abc".toByteArray()
        val output = ByteArrayOutputStream()
        val result = TorrentCreateMetainfo.create(
            ByteArrayInputStream(content), content.size.toLong(), "data.bin", output,
        )

        val expectedPieces = MessageDigest.getInstance("SHA-1").digest(content)
        val expectedInfo = bencodeDictionary(
            bencodeString("length") + bencodeInteger(content.size.toLong()),
            bencodeString("name") + bencodeString("data.bin"),
            bencodeString("piece length") + bencodeInteger(TorrentCreateMetainfo.PIECE_LENGTH_BYTES.toLong()),
            bencodeString("pieces") + bencodeString(expectedPieces),
        )
        val infoFromMetainfo = emittedInfo(output.toByteArray())
        assertArrayEquals(expectedInfo, infoFromMetainfo)
        assertEquals(sha1Hex(expectedInfo), result.infoHashHex)
        assertEquals("magnet:?xt=urn:btih:${result.infoHashHex}&dn=data.bin", result.magnetUri)
        assertEquals(1L, result.pieceCount)
        assertFalse(output.toByteArray().toString(Charsets.ISO_8859_1).contains("announce"))
    }

    @Test fun hashesMultiplePiecesAcrossTheExactBoundary() {
        val content = ByteArray(TorrentCreateMetainfo.PIECE_LENGTH_BYTES + 13) { (it * 31).toByte() }
        val output = ByteArrayOutputStream()
        val result = TorrentCreateMetainfo.create(
            ByteArrayInputStream(content), content.size.toLong(), "two pieces.bin", output,
        )
        val expectedHashes = ByteArrayOutputStream()
        var offset = 0
        while (offset < content.size) {
            val end = minOf(offset + TorrentCreateMetainfo.PIECE_LENGTH_BYTES, content.size)
            expectedHashes.write(
                MessageDigest.getInstance("SHA-1").digest(content.copyOfRange(offset, end)),
            )
            offset = end
        }
        val expectedInfo = bencodeDictionary(
            bencodeString("length") + bencodeInteger(content.size.toLong()),
            bencodeString("name") + bencodeString("two pieces.bin"),
            bencodeString("piece length") + bencodeInteger(TorrentCreateMetainfo.PIECE_LENGTH_BYTES.toLong()),
            bencodeString("pieces") + bencodeString(expectedHashes.toByteArray()),
        )

        assertEquals(2L, result.pieceCount)
        assertArrayEquals(expectedInfo, emittedInfo(output.toByteArray()))
        assertEquals("magnet:?xt=urn:btih:${result.infoHashHex}&dn=two%20pieces.bin", result.magnetUri)
    }

    @Test fun rejectsTruncatedAndOverlongStreamsBeforeWritingAnything() {
        val shortOutput = ByteArrayOutputStream()
        try {
            TorrentCreateMetainfo.create(ByteArrayInputStream(byteArrayOf(1, 2)), 3, "x", shortOutput)
            throw AssertionError("Expected EOF for short input")
        } catch (_: EOFException) {
            assertEquals(0, shortOutput.size())
        }

        val longOutput = ByteArrayOutputStream()
        try {
            TorrentCreateMetainfo.create(ByteArrayInputStream(byteArrayOf(1, 2)), 1, "x", longOutput)
            throw AssertionError("Expected rejection of excess input")
        } catch (_: IOException) {
            assertEquals(0, longOutput.size())
        }
    }

    @Test fun sanitizesNameToOneLeafAndRejectsEmptyOrOversizedNames() {
        val name = TorrentCreateMetainfo.sanitizeFilename("../folder\\file\nname.txt")
        assertEquals(".._folder_file_name.txt", name)
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.any { Character.isISOControl(it) })
        assertTrue(runCatching { TorrentCreateMetainfo.sanitizeFilename("..") }.isFailure)
        assertTrue(runCatching { TorrentCreateMetainfo.sanitizeFilename("x".repeat(256)) }.isFailure)
    }

    @Test fun rejectsUnsupportedSizeAndCancellationWithoutEmittingMetainfo() {
        val output = ByteArrayOutputStream()
        assertTrue(runCatching {
            TorrentCreateMetainfo.create(ByteArrayInputStream(byteArrayOf(1)), 0, "x", output)
        }.isFailure)
        assertTrue(runCatching {
            TorrentCreateMetainfo.create(
                ByteArrayInputStream(byteArrayOf(1)), 1, "x", output, isCancelled = { true },
            )
        }.exceptionOrNull() is CancellationException)
        assertEquals(0, output.size())
    }

    private fun emittedInfo(metainfo: ByteArray): ByteArray {
        assertTrue(metainfo.size > 9)
        assertArrayEquals("d4:info".toByteArray(Charsets.US_ASCII), metainfo.copyOfRange(0, 7))
        assertEquals('e'.code.toByte(), metainfo.last())
        return metainfo.copyOfRange(7, metainfo.size - 1)
    }

    private fun bencodeDictionary(vararg encodedEntries: ByteArray): ByteArray =
        byteArrayOf('d'.code.toByte()) + encodedEntries.fold(ByteArray(0)) { all, next -> all + next } + 'e'.code.toByte()

    private fun bencodeString(value: String): ByteArray = bencodeString(value.toByteArray(Charsets.UTF_8))

    private fun bencodeString(value: ByteArray): ByteArray =
        value.size.toString().toByteArray(Charsets.US_ASCII) + ':'.code.toByte() + value

    private fun bencodeInteger(value: Long): ByteArray =
        "i${value}e".toByteArray(Charsets.US_ASCII)

    private fun sha1Hex(value: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(value)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
