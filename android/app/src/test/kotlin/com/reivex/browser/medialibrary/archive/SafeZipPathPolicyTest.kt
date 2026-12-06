package com.reivex.browser.medialibrary.archive

import com.reivex.browser.archives.ArchivePreviewRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SafeZipPathPolicyTest {
    @Test fun caseVariantsCannotReplaceAnExistingPortableZipEntry() {
        val paths = mutableMapOf<String, Boolean>()
        assertEquals(listOf("Fotos", "capa.jpg"), SafeZipPathPolicy.register("Fotos/capa.jpg", false, paths))
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.register("fotos/CAPA.JPG", false, paths)
        }
    }

    @Test fun aDirectoryEntryMayBeDeclaredAfterItsChildren() {
        val paths = mutableMapOf<String, Boolean>()
        SafeZipPathPolicy.register("Fotos/capa.jpg", false, paths)
        assertEquals(listOf("Fotos"), SafeZipPathPolicy.register("Fotos/", true, paths))
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.register("Fotos", false, paths)
        }
    }

    @Test fun namesAndDirectoryDepthAreBounded() {
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.register("x".repeat(201), false, mutableMapOf())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.register(List(17) { "p" }.joinToString("/"), false, mutableMapOf())
        }
    }

    @Test fun resolvesOnlyRequestedFilesAndValidatesTheirPaths() {
        val catalog = listOf(
            row("Fotos/uma.jpg"),
            row("Fotos/duas.jpg"),
            row("Notas/", directory = true),
        )

        assertEquals(listOf("Fotos/duas.jpg"), SafeZipPathPolicy.select(catalog, setOf("Fotos/duas.jpg")).map { it.rawName })
    }

    @Test fun selectiveExtractionRejectsUnknownDirectoryDuplicateAndUnsafeSelections() {
        val catalog = listOf(row("Fotos/uma.jpg"), row("Notas/", directory = true))
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(catalog, setOf("missing.txt"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(catalog, setOf("Notas/"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(listOf(row("../fora.txt")), setOf("../fora.txt"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(listOf(row("same.txt"), row("same.txt")), setOf("same.txt"))
        }
    }

    @Test fun selectionMustBeNonemptyAndUnencryptedAndStayWithinEntryLimit() {
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(listOf(row("one.txt")), emptySet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(listOf(row("one.txt", encrypted = true)), setOf("one.txt"))
        }
        val oversizedCatalog = List(SafeZipPathPolicy.MAX_ENTRIES + 1) { row("file-$it.txt") }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipPathPolicy.select(oversizedCatalog, setOf("file-0.txt"))
        }
    }

    private fun row(name: String, directory: Boolean = false, encrypted: Boolean = false) =
        ArchivePreviewRow(name, name, if (directory) 0 else 1, directory, encrypted)
}
