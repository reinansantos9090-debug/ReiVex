package com.reivex.browser.archives

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.reivex.browser.medialibrary.archive.SafeZipPathPolicy
import org.junit.Assert.*
import org.junit.Test

class ArchiveIndexTest {
    private fun makeZip(vararg names: String, comment: String = "", payload: ByteArray = byteArrayOf(1, 2, 3)): ByteArray {
        val result = ByteArrayOutputStream()
        ZipOutputStream(result).use { zip ->
            zip.setComment(comment)
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) zip.write(payload)
                zip.closeEntry()
            }
        }
        return result.toByteArray()
    }

    private fun read(bytes: ByteArray, checkActive: () -> Unit = {}): List<ArchivePreviewRow> {
        val file = Files.createTempFile("reivex-zip", ".zip")
        try {
            Files.write(file, bytes)
            return Files.newByteChannel(file).use { ArchiveIndex.read(it, checkActive) }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun listsUnicodeFoldersAndSizesFromARealZipWithComment() {
        val rows = read(makeZip("mídia/", "mídia/áudio.srt", comment = "Arquivo de teste"))
        assertEquals(listOf("mídia/", "mídia/áudio.srt"), rows.map { it.name })
        assertEquals(listOf("mídia/", "mídia/áudio.srt"), rows.map { it.rawName })
        assertTrue(rows[0].directory)
        assertEquals(3L, rows[1].size)
    }

    @Test fun preservesTheFullRawNameForARealZipPathLongerThanThePreviewLimit() {
        val rawName = List(7) { "x".repeat(100) }.joinToString("/") + ".txt"
        val row = read(makeZip(rawName)).single()

        assertEquals(rawName, row.rawName)
        assertEquals(7, SafeZipPathPolicy.register(row.rawName, false, mutableMapOf()).size)
        assertEquals(513, row.name.length)
        assertTrue(row.name.endsWith("…"))
    }

    @Test fun emptyArchiveIsValid() = assertTrue(read(makeZip(comment = "vazio")).isEmpty())

    @Test fun doesNotReadOrValidateMemberPayloadAndSanitizesDisplayedNames() {
        val bytes = makeZip("uma\u202e\narquivo.txt", payload = ByteArray(100_000) { 45 })
        val localNameLen = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(26).toInt()
        bytes[30 + localNameLen] = 0 // Tamper with compressed member, not with metadata.
        val row = read(bytes).single()
        assertEquals("uma��arquivo.txt", row.name)
        assertEquals(100_000L, row.size)
    }

    @Test fun truncatedOrInvalidFileIsRejected() {
        assertThrows(IOException::class.java) { read(byteArrayOf(1, 2, 3)) }
        val real = makeZip("file")
        assertThrows(IOException::class.java) { read(real.copyOf(real.size - 1)) }
    }

    @Test fun rejectsForgedEntryCountAndOversizedIndexes() {
        val real = makeZip("one", "two")
        val end = real.size - 22
        val buf = ByteBuffer.wrap(real).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(end + 8, 1).putShort(end + 10, 1)
        assertThrows(IOException::class.java) { read(real) }
        buf.putShort(end + 8, 2).putShort(end + 10, 2).putInt(end + 12, 3 * 1024 * 1024)
        assertThrows(ArchivePreviewLimit::class.java) { read(real) }
    }

    @Test fun listWorkCanBeCancelled() {
        assertThrows(InterruptedException::class.java) { read(makeZip("first")) { throw InterruptedException() } }
    }

    @Test fun onlyOffersRecognizedZipContainers() {
        assertTrue(isPreviewableArchive("foto.CBZ", "application/octet-stream"))
        assertTrue(isPreviewableArchive("bundle.AAB", "application/octet-stream"))
        assertTrue(isPreviewableArchive("sem extensão", "application/zip; charset=utf-8"))
        assertFalse(isPreviewableArchive("arquivo.tar.gz", "application/gzip"))
        assertFalse(isPreviewableArchive("documento.pdf", "application/pdf"))
    }
}
