package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadFolderRulesSnapshotTest {
    private val savedTree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"

    @Test fun suggestsByInitialHostExtensionAndConfirmedSizeOnlyWithAValidGrant() {
        val rule = DownloadDestinationRulePolicy.Rule(
            "r", "example.test", "mp4", 100L, null,
            DownloadDestinationRulePolicy.Destination("r", DownloadDestinationRulePolicy.DestinationKind.SAF_TREE),
        )
        val snapshot = DownloadFolderRules.Snapshot(listOf(DownloadFolderRules.Entry(rule, savedTree)), setOf(savedTree))
        assertEquals(savedTree, snapshot.suggest("https://example.test/path?q=ignored", "file.mp4", 100L)?.tree)
        assertNull(snapshot.suggest("https://sub.example.test/path", "file.mp4", 500L))
        assertNull(snapshot.suggest("https://example.test/path", "file.mp4", null))
        assertNull(snapshot.copy(writeGrants = emptySet()).suggest("https://example.test/path", "file.mp4", 500L))
    }

    @Test fun orderedMatchKeepsDestinationAndPriorityTogether() {
        val alternate = "content://com.android.externalstorage.documents/tree/primary%3AOther"
        fun entry(id: String, tree: String, priority: DownloadDestinationRulePolicy.Priority? = null) =
            DownloadFolderRules.Entry(
                DownloadDestinationRulePolicy.Rule(id, "example.test", "mp4", 1, null,
                    DownloadDestinationRulePolicy.Destination(id, DownloadDestinationRulePolicy.DestinationKind.SAF_TREE),
                    priority),
                tree,
            )
        val preferred = entry("first", savedTree)
        val high = entry("next", alternate, DownloadDestinationRulePolicy.Priority.HIGH)
        val snapshot = DownloadFolderRules.Snapshot(listOf(preferred, high), setOf(savedTree, alternate))
        val url = "https://example.test/file.mp4"
        assertEquals(DownloadFolderRules.Suggestion(savedTree, null), snapshot.suggest(url, "file.mp4", 1L))
        assertEquals(DownloadFolderRules.Suggestion(alternate, DownloadDestinationRulePolicy.Priority.HIGH),
            snapshot.copy(entries = listOf(high, preferred)).suggest(url, "file.mp4", 1L))
        assertNull(snapshot.suggest(url, "file.mp4", 1L, manualDestination = true))
        assertNull(snapshot.copy(writeGrants = setOf(alternate)).suggest(url, "file.mp4", 1L))
        assertNull(snapshot.suggest(url, "file.mp4", null))
    }

    @Test fun enqueueRejectsUsingPriorityWithoutItsReviewedFolder() {
        val high = DownloadFolderRules.Suggestion(savedTree, DownloadDestinationRulePolicy.Priority.HIGH)
        assertTrue(high.initialHighPriorityForEnqueue(savedTree) { true })
        assertFalse(high.copy(priority = DownloadDestinationRulePolicy.Priority.NORMAL)
            .initialHighPriorityForEnqueue(savedTree) { true })
        assertFalse(high.copy(priority = null).initialHighPriorityForEnqueue(savedTree) { true })
        assertThrows(IllegalArgumentException::class.java) { high.initialHighPriorityForEnqueue(savedTree) { false } }
        assertThrows(IllegalArgumentException::class.java) { high.initialHighPriorityForEnqueue("default") { true } }
    }
}
