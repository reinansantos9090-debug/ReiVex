package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadFolderRulesSnapshotTest {
    private val savedTree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"

    @Test fun suggestsByInitialHostExtensionAndConfirmedSizeOnlyWithAValidGrant() {
        val rule = DownloadDestinationRulePolicy.Rule(
            "r", "example.test", "mp4", 100L, null,
            DownloadDestinationRulePolicy.Destination("r", DownloadDestinationRulePolicy.DestinationKind.SAF_TREE),
        )
        val snapshot = DownloadFolderRules.Snapshot(listOf(DownloadFolderRules.Entry(rule, savedTree)), setOf(savedTree))
        assertEquals(savedTree, snapshot.suggest("https://example.test/path?q=ignored", "file.mp4", 100L))
        assertNull(snapshot.suggest("https://sub.example.test/path", "file.mp4", 500L))
        assertNull(snapshot.suggest("https://example.test/path", "file.mp4", null))
        assertNull(snapshot.copy(writeGrants = emptySet()).suggest("https://example.test/path", "file.mp4", 500L))
    }
}
