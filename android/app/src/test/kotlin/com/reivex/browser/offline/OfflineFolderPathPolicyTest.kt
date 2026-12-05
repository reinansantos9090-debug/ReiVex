package com.reivex.browser.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineFolderPathPolicyTest {
    @Test fun legacyCollectionNameIsKeptLiteralAndBreadcrumbIsReadable() {
        val path = OfflineFolderPathPolicy.create("legacy/collection\\name", listOf("Books", "Kotlin"))!!
        assertEquals("legacy/collection\\name › Books › Kotlin", OfflineFolderPathPolicy.breadcrumb(path))
        assertEquals("legacy/collection\\name", path.collection)
    }

    @Test fun prefixQueriesCompareWholeComponentsAndCollectionBoundaries() {
        val root = OfflineFolderPathPolicy.create("Reading", emptyList())!!
        val folder = OfflineFolderPathPolicy.create("Reading", listOf("Art"))!!
        val child = OfflineFolderPathPolicy.create("Reading", listOf("Art", "History"))!!
        val similarPrefix = OfflineFolderPathPolicy.create("Reading", listOf("Artist"))!!
        val otherCollection = OfflineFolderPathPolicy.create("Other", listOf("Art", "History"))!!
        assertTrue(OfflineFolderPathPolicy.contains(root, child))
        assertTrue(OfflineFolderPathPolicy.isDescendant(folder, child))
        assertFalse(OfflineFolderPathPolicy.contains(folder, similarPrefix))
        assertFalse(OfflineFolderPathPolicy.contains(folder, otherCollection))
        assertFalse(OfflineFolderPathPolicy.isDescendant(folder, folder))
    }

    @Test fun navigateUpMovesOneRelativeLevelAndStopsAtCollectionRoot() {
        val root = OfflineFolderPathPolicy.create("Reading", emptyList())!!
        val one = OfflineFolderPathPolicy.create("Reading", listOf("Art"))!!
        val two = OfflineFolderPathPolicy.create("Reading", listOf("Art", "History"))!!
        assertEquals(one, OfflineFolderPathPolicy.navigateUp(two))
        assertEquals(root, OfflineFolderPathPolicy.navigateUp(one))
        assertNull(OfflineFolderPathPolicy.navigateUp(root))
    }

    @Test fun rejectsEmptyControlsSeparatorsAndBoundOverflow() {
        assertNull(OfflineFolderPathPolicy.create("", emptyList()))
        assertNull(OfflineFolderPathPolicy.create("bad\ncollection", emptyList()))
        assertNull(OfflineFolderPathPolicy.create("Reading", listOf("")))
        assertNull(OfflineFolderPathPolicy.create("Reading", listOf("folder/name")))
        assertNull(OfflineFolderPathPolicy.create("Reading", listOf("..")))
        assertNull(OfflineFolderPathPolicy.create("Reading", listOf("x".repeat(OfflineFolderPathPolicy.MAX_COMPONENT_CHARS + 1))))
        assertNull(OfflineFolderPathPolicy.create("Reading", List(OfflineFolderPathPolicy.MAX_COMPONENTS + 1) { "x" }))
    }
}
