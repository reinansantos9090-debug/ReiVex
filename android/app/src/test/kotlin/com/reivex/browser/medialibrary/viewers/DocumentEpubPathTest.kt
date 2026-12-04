package com.reivex.browser.medialibrary.viewers

import com.reivex.browser.archives.ArchiveIndex
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentEpubPathTest {
    private fun storedPathsFromRealEpub(): Set<String> {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            listOf(
                "mimetype",
                "META-INF/container.xml",
                "OEBPS/package.opf",
                "OEBPS/chapter.xhtml",
                "Text/chapter.xhtml",
            ).forEach { path ->
                zip.putNextEntry(ZipEntry(path))
                zip.write("benign EPUB test content".toByteArray())
                zip.closeEntry()
            }
        }
        val file = Files.createTempFile("reivex-epub", ".epub")
        try {
            Files.write(file, output.toByteArray())
            return Files.newByteChannel(file).use { channel -> ArchiveIndex.read(channel).map { it.rawName }.toSet() }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun resolvesDotAndParentChapterReferencesAgainstTheOpfDirectory() {
        val stored = storedPathsFromRealEpub()

        assertEquals("OEBPS/chapter.xhtml", resolveEpubChapterPath("OEBPS/package.opf", "./chapter.xhtml", stored))
        assertEquals("Text/chapter.xhtml", resolveEpubChapterPath("OEBPS/package.opf", "../Text/chapter.xhtml", stored))
        assertEquals("OEBPS/chapter.xhtml", resolveEpubChapterPath("OEBPS/package.opf", "./chapter.xhtml#section", stored))
    }

    @Test fun rejectsAbsoluteRemoteAndOutOfArchiveChapterReferences() {
        val stored = storedPathsFromRealEpub()

        assertNull(resolveEpubChapterPath("OEBPS/package.opf", "/OEBPS/chapter.xhtml", stored))
        assertNull(resolveEpubChapterPath("OEBPS/package.opf", "https://example.invalid/chapter.xhtml", stored))
        assertNull(resolveEpubChapterPath("OEBPS/package.opf", "../../outside.xhtml", stored))
        assertNull(resolveEpubChapterPath("OEBPS/package.opf", "./missing.xhtml", stored))
    }
}
