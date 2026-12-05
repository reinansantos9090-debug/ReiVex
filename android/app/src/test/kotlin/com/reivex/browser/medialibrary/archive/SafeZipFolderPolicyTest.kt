package com.reivex.browser.medialibrary.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CancellationException

class SafeZipFolderPolicyTest {
    @Test fun acceptsHierarchyAndKeepsEmptyFolderNames() {
        val seen = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        assertEquals(listOf("Pasta"), SafeZipFolderPolicy.registerPath(listOf("Pasta"), true, seen))
        assertEquals(listOf("Pasta", "vazia"), SafeZipFolderPolicy.registerPath(listOf("Pasta", "vazia"), true, seen))
        assertEquals(listOf("Pasta", "arquivo.txt"), SafeZipFolderPolicy.registerPath(listOf("Pasta", "arquivo.txt"), false, seen))
    }

    @Test fun rejectsTraversalAndFileDirectoryConflicts() {
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "..", "fora.txt"), false, mutableMapOf())
        }
        val seen = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        SafeZipFolderPolicy.registerPath(listOf("Pasta", "same"), false, seen)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "same", "child"), false, seen)
        }
        val other = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        SafeZipFolderPolicy.registerPath(listOf("Pasta", "folder", "child"), false, other)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "folder"), false, other)
        }
    }

    @Test fun rejectsCaseAndUnicodeEquivalentPathAliases() {
        val casePaths = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        SafeZipFolderPolicy.registerPath(listOf("Pasta", "Fotos", "um.jpg"), false, casePaths)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "fotos", "dois.jpg"), false, casePaths)
        }

        val unicodePaths = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        SafeZipFolderPolicy.registerPath(listOf("Pasta", "café.txt"), false, unicodePaths)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "cafe\u0301.txt"), false, unicodePaths)
        }

        val prefixPaths = mutableMapOf<String, SafeZipFolderPolicy.SeenPath>()
        SafeZipFolderPolicy.registerPath(listOf("Pasta", "Álbum", "um.jpg"), false, prefixPaths)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerPath(listOf("Pasta", "a\u0301lbum", "dois.jpg"), false, prefixPaths)
        }
    }

    @Test fun rejectsDestinationSameAsOrInsideSourceAndAllowsSeparateParent() {
        val input = setOf("primary\u0000source", "primary\u0000nested-child")
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireDestinationDisjoint("primary\u0000source", input)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireDestinationDisjoint("primary\u0000nested-child", input)
        }
        SafeZipFolderPolicy.requireDestinationDisjoint("primary\u0000unrelated", input)
    }

    @Test fun rejectsInputOrPriorOutputDocumentAliases() {
        val inputs = setOf("authority\u0000input")
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireNewOutputIdentity("authority\u0000input", inputs, emptySet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireNewOutputIdentity("authority\u0000prior-output", inputs, setOf("authority\u0000prior-output"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireNewOutputIdentity(null, inputs, emptySet())
        }
        SafeZipFolderPolicy.requireNewOutputIdentity("authority\u0000fresh", inputs, emptySet())
    }

    @Test fun repeatedDocumentIdentityRejectsAliasesAndDirectoryCycles() {
        val seen = mutableSetOf<String>()
        SafeZipFolderPolicy.registerDocumentIdentity("authority\u0000root", seen)
        SafeZipFolderPolicy.registerDocumentIdentity("authority\u0000child", seen)
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerDocumentIdentity("authority\u0000root", seen)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.registerDocumentIdentity("authority\u0000child", seen)
        }
    }

    @Test fun enforcesEntryFileTotalAndCancellationLimits() {
        assertThrows(IllegalArgumentException::class.java) { SafeZipFolderPolicy.requireEntryCount(0) }
        assertThrows(IllegalArgumentException::class.java) { SafeZipFolderPolicy.requireEntryCount(SafeZipFolderPolicy.MAX_ENTRIES + 1) }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireFileBytes(0, 0, (SafeZipFolderPolicy.MAX_FILE_BYTES + 1).toInt())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeZipFolderPolicy.requireFileBytes(0, SafeZipFolderPolicy.MAX_TOTAL_BYTES, 1)
        }
        assertThrows(CancellationException::class.java) { SafeZipFolderPolicy.requireActive(false) }
        SafeZipFolderPolicy.requireActive(true)
    }
}
