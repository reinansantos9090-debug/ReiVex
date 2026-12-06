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
    @Test fun multifileUsesOneContinuousPieceStreamAndCanonicalFileList() {
        val piece = TorrentCreateMetainfo.PIECE_LENGTH_BYTES
        val first = ByteArray(piece - 3) { (it * 31).toByte() }
        val second = ByteArray(10) { (it + 14).toByte() }
        val a = multiInput("a.bin", first)
        val b = multiInput("b.bin", second)
        val digest = MessageDigest.getInstance("SHA-1")
        val full = first + second
        val hashes = digest.digest(full.copyOfRange(0, piece)) + digest.digest(full.copyOfRange(piece, full.size))
        fun entry(name: String, size: Int) = bencodeDictionary(
            bencodeString("length") + bencodeInteger(size.toLong()),
            bencodeString("path") + byteArrayOf('l'.code.toByte()) + bencodeString(name) + byteArrayOf('e'.code.toByte()),
        )
        val expected = bencodeDictionary(
            bencodeString("files") + byteArrayOf('l'.code.toByte()) + entry("a.bin", first.size) +
                entry("b.bin", second.size) + byteArrayOf('e'.code.toByte()),
            bencodeString("name") + bencodeString("My files"),
            bencodeString("piece length") + bencodeInteger(piece.toLong()),
            bencodeString("pieces") + bencodeString(hashes),
        )
        val output = ByteArrayOutputStream()
        val result = TorrentCreateMetainfo.createMultiple(listOf(b, a), "My files", output)
        val secondOutput = ByteArrayOutputStream()
        assertEquals(result, TorrentCreateMetainfo.createMultiple(listOf(a, b), "My files", secondOutput))
        assertArrayEquals(output.toByteArray(), secondOutput.toByteArray())
        assertArrayEquals(expected, emittedInfo(output.toByteArray()))
        assertEquals(sha1Hex(expected), result.infoHashHex)
        assertEquals(full.size.toLong(), result.fileSize)
        assertEquals(2L, result.pieceCount)
    }

    @Test fun multifileRejectsAliasesTraversalUnknownLengthsAndCancelledWork() {
        val output = ByteArrayOutputStream()
        val ok = multiInput("first.bin", byteArrayOf(1))
        val second = multiInput("second.bin", byteArrayOf(2))
        val valid = listOf(ok, second)
        for (name in listOf("../bad", "space ", ".", "COM1.txt", "folder/file", "A:drive")) {
            assertTrue(runCatching {
                TorrentCreateMetainfo.createMultiple(listOf(ok, second.copy(name = name)), "Files", output)
            }.isFailure)
        }
        for (inputs in listOf(listOf(ok), listOf(ok, ok.copy(name = "FIRST.BIN")),
            listOf(ok.copy(name = "café"), second.copy(name = "cafe\u0301")), listOf(ok, second.copy(size = 0)),
            listOf(ok, second.copy(size = 2)), listOf(ok.copy(size = 2), second),
            listOf(ok.copy(open = { ByteArrayInputStream(byteArrayOf(1, 2)) }), second),
            listOf(ok.copy(size = TorrentCreateMetainfo.MAX_FILE_SIZE_BYTES), second))) {
            assertTrue(runCatching { TorrentCreateMetainfo.createMultiple(inputs, "Files", output) }.isFailure)
        }
        val cancelled = runCatching { TorrentCreateMetainfo.createMultiple(valid, "Files", output) { true } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(0, output.size())
    }

    @Test fun nestedPathsHaveDeterministicInfoAndPieceOrder() {
        fun input(path: List<String>, data: ByteArray) =
            TorrentCreateMetainfo.TreeInput(path, data.size.toLong()) { ByteArrayInputStream(data) }
        fun entry(path: List<String>, size: Int) = bencodeDictionary(
            bencodeString("length") + bencodeInteger(size.toLong()),
            bencodeString("path") + list(path.map(::bencodeString)),
        )
        val first = ByteArray(TorrentCreateMetainfo.PIECE_LENGTH_BYTES - 2) { 5 }
        val second = byteArrayOf(6, 7, 8)
        val third = byteArrayOf(9)
        val a = input(listOf("folder", "a"), first)
        val b = input(listOf("folder", "b"), second)
        val c = input(listOf("z"), third)
        val digest = MessageDigest.getInstance("SHA-1")
        val expected = bencodeDictionary(
            bencodeString("files") + list(listOf(entry(a.path, first.size), entry(b.path, second.size), entry(c.path, third.size))),
            bencodeString("name") + bencodeString("Files"),
            bencodeString("piece length") + bencodeInteger(TorrentCreateMetainfo.PIECE_LENGTH_BYTES.toLong()),
            bencodeString("pieces") + bencodeString(digest.digest(first + byteArrayOf(6, 7)) + digest.digest(byteArrayOf(8, 9))),
        )
        val output = ByteArrayOutputStream()
        assertEquals(sha1Hex(expected), TorrentCreateMetainfo.createTree(listOf(c, b, a), "Files", output).infoHashHex)
        assertArrayEquals(expected, emittedInfo(output.toByteArray()))
        val single = ByteArrayOutputStream()
        TorrentCreateMetainfo.createTree(listOf(a), "Files", single)
        assertTrue(single.toString("ISO-8859-1").contains("4:pathl6:folder1:ae"))
    }

    @Test fun nestedCollisionsAndInvalidPathsAreRejectedBeforeOpeningSources() {
        var opened = false
        fun entry(vararg path: String) = TorrentCreateMetainfo.TreeInput(path.toList(), 1L) {
            opened = true
            ByteArrayInputStream(byteArrayOf(7))
        }
        val output = ByteArrayOutputStream()
        for (entries in listOf(
            listOf(entry("a", "x"), entry("A", "y")),
            listOf(entry("a"), entry("a", "x")),
            listOf(entry("a", "x"), entry("a")),
            listOf(entry("a", ".")),
            listOf(entry(*Array(17) { "a" })),
            listOf(entry(*Array(5) { "a".repeat(250) })),
        )) {
            assertTrue(runCatching { TorrentCreateMetainfo.createTree(entries, "Files", output) }.isFailure)
        }
        assertFalse(opened)
        assertEquals(0, output.size())
    }

    private fun list(values: List<ByteArray>): ByteArray =
        values.fold(byteArrayOf('l'.code.toByte())) { result, value -> result + value } + 'e'.code.toByte()

    private fun multiInput(name: String, bytes: ByteArray) =
        TorrentCreateMetainfo.MultiInput(name, bytes.size.toLong()) { ByteArrayInputStream(bytes) }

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
