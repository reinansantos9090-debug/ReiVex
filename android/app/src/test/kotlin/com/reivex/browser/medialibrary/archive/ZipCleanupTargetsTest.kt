package com.reivex.browser.medialibrary.archive

import org.junit.Assert.assertEquals
import org.junit.Test

class ZipCleanupTargetsTest {
    @Test fun manualRollbackRetainsDirectoriesAndOnlyRemovesFilesFromThisRun() {
        val created = listOf("staging" to true, "folder" to true, "first" to false, "second" to false)
        val remaining = mutableSetOf("staging", "folder", "first", "second", "kept")
        zipCleanupTargets(created, includeDirectories = false).forEach { (name, directory) ->
            check(!directory)
            remaining.remove(name)
        }

        assertEquals(setOf("staging", "folder", "kept"), remaining)
    }
}
