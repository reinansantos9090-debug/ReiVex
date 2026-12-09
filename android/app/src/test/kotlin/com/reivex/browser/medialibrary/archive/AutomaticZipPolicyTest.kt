package com.reivex.browser.medialibrary.archive

import com.reivex.browser.archives.ArchiveIndex
import com.reivex.browser.archives.ArchivePreviewRow
import com.reivex.browser.downloads.DownloadAutomaticZip
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticZipPolicyTest {
    @Test fun ignoresOtherZipBasedContainersAndNonSuffixNames() {
        assertTrue(DownloadAutomaticZip.zipName("Fotos.ZIP"))
        listOf(".zip", "app.apk", "revista.cbz", "livro.epub", "file.zip.exe", "query.zip?name=other")
            .forEach { assertFalse(DownloadAutomaticZip.zipName(it)) }
    }

    @Test fun catalogRejectsUnsafeOrUnsupportedEntriesBeforeWriting() {
        listOf(
            listOf(row("../outside.txt")),
            listOf(row("foo\\other.txt")),
            listOf(row("same"), row("same")),
            listOf(row("foo"), row("foo/bar.txt")),
            listOf(row("foo/bar.txt"), row("Foo/BAR.txt")),
            listOf(row("foo/one.txt"), row("Foo/two.txt")),
            listOf(row("foo/\u202Etxt.abc")),
            listOf(row("locked").copy(encrypted = true)),
            listOf(row("linked").copy(unixLink = true)),
            listOf(row("unsupported").copy(method = 12)),
            listOf(row("large").copy(size = SafeZipPathPolicy.MAX_ENTRY_BYTES + 1)),
            listOf(row("large").copy(size = 2L shl 20)),
            List(6) { row("file$it").copy(size = 200L shl 20, compressedSize = 20L shl 20) },
            List(3) { row("file$it").copy(size = 1L shl 20, compressedSize = 1_050L) },
        ).forEach { catalog ->
            assertThrows(IllegalArgumentException::class.java) { SafeZipPathPolicy.validateAutomatic(catalog) }
        }
    }

    @Test fun acceptsActualDeflatedZipWithDirectoryAndDataDescriptors() {
        val path = Files.createTempFile("reivex-auto-zip", ".zip")
        try {
            val bytes = "conteúdo verificado".toByteArray()
            ZipOutputStream(Files.newOutputStream(path)).use { zip ->
                zip.putNextEntry(ZipEntry("notas/"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("notas/anotação.txt"))
                zip.write(bytes)
                zip.closeEntry()
            }
            val entries = Files.newByteChannel(path).use { channel ->
                SafeZipPathPolicy.validateAutomatic(ArchiveIndex.read(channel))
            }
            assertEquals(setOf("notas/", "notas/anotação.txt"), entries.keys)
            assertEquals(bytes.size.toLong(), entries.getValue("notas/anotação.txt").size)
            assertEquals(CRC32().apply { update(bytes) }.value, entries.getValue("notas/anotação.txt").crc)
            ZipInputStream(Files.newInputStream(path)).use { zip ->
                // Android/JDK's ZIP reader sets CRC and compressed size after draining a deflated entry.
                repeat(2) {
                    val entry = zip.nextEntry
                    while (zip.read() != -1) { /* Drain the entry to verify its data descriptor. */ }
                    val expected = entries.getValue(entry.name)
                    assertEquals(expected.crc, entry.crc)
                    assertEquals(expected.compressedSize, entry.compressedSize)
                }
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun row(name: String) = ArchivePreviewRow(name, name, 100, false, false, 60, 0, ZipEntry.DEFLATED)
}
