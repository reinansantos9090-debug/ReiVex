package com.reivex.browser.filehub

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Test

class NearbyFolderArchiveTest {
    @Test fun realZipRetainsParentPathEmptyDirAndFileBytes() {
        val output = ByteArrayOutputStream()
        val payload = "conteúdo".toByteArray()
        NearbyFolderArchive.write(listOf(
            NearbyFolderEntry(listOf("Projetos")),
            NearbyFolderEntry(listOf("Projetos","vazia")),
            NearbyFolderEntry(listOf("Projetos","instruções.txt")) { ByteArrayInputStream(payload) },
        ), output)
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { input ->
            assertEquals("Projetos/", input.nextEntry.name)
            assertEquals("Projetos/vazia/", input.nextEntry.name)
            assertEquals("Projetos/instruções.txt", input.nextEntry.name)
            assertArrayEquals(payload, input.readBytes())
            assertNull(input.nextEntry)
        }
    }

    @Test fun rejectsNavigationPathsAndWindowsNameCollisions() {
        for (name in listOf("../out.txt", "..", "a\\b", "NUL.txt", "com9", "file. ", "bad\u202ename")) {
            assertThrows(IOException::class.java) {
                NearbyFolderArchive.write(listOf(NearbyFolderEntry(listOf("Pasta", name))), ByteArrayOutputStream())
            }
        }
        assertThrows(IOException::class.java) {
            NearbyFolderArchive.write(listOf(
                NearbyFolderEntry(listOf("Pasta","ABC")), NearbyFolderEntry(listOf("Pasta","abc")),
            ), ByteArrayOutputStream())
        }
    }

    @Test fun limitsActualSourceBytesEvenWhenHighlyCompressible() {
        assertThrows(NearbyFolderArchiveLimit::class.java) {
            NearbyFolderArchive.write(listOf(NearbyFolderEntry(listOf("arquivo")) {
                ByteArrayInputStream(ByteArray(2048))
            }), ByteArrayOutputStream(), limit = 1024)
        }
    }
}
