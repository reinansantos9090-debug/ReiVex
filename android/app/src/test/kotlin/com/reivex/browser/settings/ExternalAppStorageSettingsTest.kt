package com.reivex.browser.settings

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExternalAppStorageSettingsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun readsAppFoldersWithoutCountingSiblingsOrDuplicateRoots() {
        val app = temp.newFolder("app")
        File(app, "file").writeBytes(ByteArray(7))
        val nested = File(app, "nested").apply { mkdir() }
        File(nested, "file").writeBytes(ByteArray(4))
        temp.newFile("outside").writeBytes(ByteArray(99))
        assertEquals(11L, measureExternalAppFiles(listOf(app, app), isSymbolicLink = { Files.isSymbolicLink(it.toPath()) }))
        assertNull(measureExternalAppFiles(listOf(app), maxEntries = 2, isSymbolicLink = { Files.isSymbolicLink(it.toPath()) }))
        assertNull(measureExternalAppFiles(emptyList()))
    }

    @Test fun skipsSymbolicLinksWithoutFollowingThemOutsideTheAppFolder() {
        val app = temp.newFolder("app")
        val outside = temp.newFolder("outside")
        File(outside, "private.txt").writeBytes(ByteArray(99))
        File(app, "own.txt").writeBytes(ByteArray(5))
        Files.createSymbolicLink(File(app, "linked-folder").toPath(), outside.toPath())
        Files.createSymbolicLink(File(app, "broken-link").toPath(), outside.toPath().resolve("missing"))
        assertEquals(5L, measureExternalAppFiles(listOf(app), isSymbolicLink = { Files.isSymbolicLink(it.toPath()) }))
    }
}
