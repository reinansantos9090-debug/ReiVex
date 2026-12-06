package com.reivex.browser.updates

import org.junit.Assert.*
import org.junit.Test

class ReleaseModelsTest {
    @Test fun rejectsUntrustedRepositoryInputs() {
        assertTrue(ReleaseSource.validRepo("owner/repo-name"))
        listOf("https://github.com/owner/repo", "owner/../repo", "owner/..", "owner/%2e", "owner/repo?token=x",
            "owner/repo#x", "owner/repo/path", "owner/repo\\x", "owner@other/repo").forEach {
            assertFalse(it, ReleaseSource.validRepo(it))
        }
    }

    @Test fun comparisonDoesNotGuessNonSemVerTags() {
        assertEquals(TagRelation.UNCOMPARABLE, compareReleaseTag("snapshot-12", "snapshot-11"))
        assertEquals(TagRelation.SAME, compareReleaseTag("snapshot-11", "snapshot-11"))
        assertEquals(TagRelation.UNCOMPARABLE, compareReleaseTag("v2.0.0", ""))
        assertEquals(TagRelation.UNCOMPARABLE, compareReleaseTag("v2.0.0-rc.01", "v1.0.0"))
    }

    @Test fun comparesSemVerIncludingPrereleasesAndIgnoresBuildMetadata() {
        assertEquals(TagRelation.NEWER, compareReleaseTag("v1.12.0", "1.2.3"))
        assertEquals(TagRelation.OLDER, compareReleaseTag("1.2.3-rc.9", "1.2.3-rc.10"))
        assertEquals(TagRelation.OLDER, compareReleaseTag("1.2.3-rc.9", "1.2.3"))
        assertEquals(TagRelation.SAME, compareReleaseTag("1.2.3+new", "v1.2.3+old"))
    }
}
