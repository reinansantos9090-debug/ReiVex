package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorrentFilePriorityPolicyTest {
    @Test fun onlyCurrentMetadataIdsReceiveTheirExplicitPreference() {
        val result = TorrentFilePriorityPolicy.assignments(
            listOf("file-a", "file-b", "file-c"),
            listOf(
                TorrentFilePriorityPolicy.FilePreference("file-a", TorrentFilePriorityPolicy.Preference.SKIPPED),
                TorrentFilePriorityPolicy.FilePreference("file-b", TorrentFilePriorityPolicy.Preference.HIGH),
                TorrentFilePriorityPolicy.FilePreference("deleted-file", TorrentFilePriorityPolicy.Preference.SKIPPED),
            ),
        )!!
        assertEquals(listOf(
            TorrentFilePriorityPolicy.Assignment(0, "file-a", TorrentFilePriorityPolicy.Preference.SKIPPED),
            TorrentFilePriorityPolicy.Assignment(1, "file-b", TorrentFilePriorityPolicy.Preference.HIGH),
            TorrentFilePriorityPolicy.Assignment(2, "file-c", null),
        ), result)
    }

    @Test fun noPreferencesPreservesCurrentBehaviorAndEmptyMetadataIsEmpty() {
        assertEquals(listOf(
            TorrentFilePriorityPolicy.Assignment(0, "one", null),
            TorrentFilePriorityPolicy.Assignment(1, "two", null),
        ), TorrentFilePriorityPolicy.assignments(listOf("one", "two"), emptyList()))
        assertEquals(emptyList<TorrentFilePriorityPolicy.Assignment>(),
            TorrentFilePriorityPolicy.assignments(emptyList(), emptyList()))
    }

    @Test fun ambiguousOrInvalidMetadataCannotCreateAssignments() {
        assertNull(TorrentFilePriorityPolicy.assignments(listOf("same", "same"), emptyList()))
        assertNull(TorrentFilePriorityPolicy.assignments(listOf(""), emptyList()))
        assertNull(TorrentFilePriorityPolicy.assignments(listOf("bad\nid"), emptyList()))
        assertNull(TorrentFilePriorityPolicy.assignments(
            List(TorrentFilePriorityPolicy.MAX_FILES + 1) { "file-$it" }, emptyList()))
    }

    @Test fun conflictingDuplicatePreferencesFailClosedToPreserve() {
        val id = "file"
        val result = TorrentFilePriorityPolicy.assignments(listOf(id), listOf(
            TorrentFilePriorityPolicy.FilePreference(id, TorrentFilePriorityPolicy.Preference.HIGH),
            TorrentFilePriorityPolicy.FilePreference(id, TorrentFilePriorityPolicy.Preference.SKIPPED),
        ))!!
        assertEquals(null, result.single().preference)
    }
    @Test
    fun selectedHighAndSkippedFilesMapToNativePriorities() {
        val result = nativeTorrentFilePriorities(
            4,
            listOf(TorrentMember("three.txt", 7, index = 3), TorrentMember("zero.txt", 9, index = 0),
                TorrentMember("one.txt", 6, index = 1)),
            selected = setOf(0, 3),
            high = setOf(3),
        )
        org.junit.Assert.assertEquals(
            listOf(com.frostwire.jlibtorrent.Priority.NORMAL, com.frostwire.jlibtorrent.Priority.IGNORE,
                com.frostwire.jlibtorrent.Priority.IGNORE, com.frostwire.jlibtorrent.Priority.SEVEN),
            result.toList(),
        )
    }
}
