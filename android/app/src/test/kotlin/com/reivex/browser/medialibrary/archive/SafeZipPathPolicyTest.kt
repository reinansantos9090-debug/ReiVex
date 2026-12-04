package com.reivex.browser.medialibrary.archive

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
}
