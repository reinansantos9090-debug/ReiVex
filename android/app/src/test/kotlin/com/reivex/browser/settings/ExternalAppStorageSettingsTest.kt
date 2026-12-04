package com.reivex.browser.settings

import java.io.File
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
        assertEquals(11L, measureExternalAppFiles(listOf(app, app)))
        assertNull(measureExternalAppFiles(listOf(app), maxEntries = 2))
        assertNull(measureExternalAppFiles(emptyList()))
    }
}
