package com.reivex.browser.updates

import com.reivex.browser.projects.Project
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

// Exercise the Android JSON implementation, not the mockable SDK stubs.
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class ReleaseProjectLinkTest {
    @Test fun legacyManualSourceAndCacheRemainIntact() {
        val old = JSONObject("""{
            "id":"source","project":"Manual","repository":"owner/example","knownTag":"1.0.0",
            "lastSuccess":42, "releases":[{"id":5,"tag_name":"1.1.0","name":"Release","opened":true}]
        }""")
        val decoded = checkNotNull(decodeStatus(old))
        assertNull(decoded.source.projectId)
        assertEquals(ProjectLinkState.MANUAL, decoded.withLocalProject(null).projectLinkState)
        assertEquals("1.0.0", decoded.source.knownTag)
        assertEquals(42L, decoded.lastSuccess)
        assertTrue(decoded.releases.single().opened)
    }

    @Test fun renamesAndVersionChangesResolveByIdWithoutRewritingFallbackOrCache() {
        val source = ReleaseSource("source", "Fallback", "owner/example", "1.0.0", projectId = "stable")
        val stored = ReleaseStatus(source, lastSuccess = 42)
        val local = Project(id = "stable", name = "Renamed", version = "2.0.0")
        val effective = stored.withLocalProject(local)
        assertEquals("Renamed", effective.source.project)
        assertEquals("2.0.0", effective.source.knownTag)
        assertEquals(ProjectLinkState.LINKED, effective.projectLinkState)
        assertEquals(42L, effective.lastSuccess)
        assertEquals("1.0.0", stored.source.knownTag)
        assertEquals(stored, decodeStatus(encodeStatus(stored)))
        assertEquals("3.0.0", stored.withLocalProject(local.copy(version = "3.0.0")).source.knownTag)
    }

    @Test fun missingOrLoadingProjectsDoNotCompareAgainstOutdatedFallbackVersion() {
        val stored = ReleaseStatus(ReleaseSource("source", "Old name", "owner/example", "1.0.0", projectId = "stable"))
        val missing = stored.withLocalProject(Project(id = "other", name = "Old name", version = "10.0.0"))
        assertEquals(ProjectLinkState.MISSING, missing.projectLinkState)
        assertEquals("Old name", missing.source.project)
        assertEquals(TagRelation.UNCOMPARABLE, compareReleaseTag("2.0.0", missing.source.knownTag))
        assertEquals(ProjectLinkState.LOADING, stored.withLocalProject(null, projectsLoaded = false).projectLinkState)
        assertEquals(ProjectLinkState.UNAVAILABLE, stored.withLocalProject(null, projectsFailed = true).projectLinkState)
        val unversioned = stored.withLocalProject(Project(id = "stable", name = "Renamed"))
        assertEquals("", unversioned.source.knownTag)
    }
    @Test fun prefillUsesOnlyOfficialGitHubRepositoryPathAndNeverUrlMetadata() {
        assertEquals("owner/repo", extractGitHubRepository("https://github.com/owner/repo.git?private=value#extra"))
        assertNull(extractGitHubRepository("https://github.com.example.com/owner/repo"))
        assertNull(extractGitHubRepository("https://user:secret@github.com/owner/repo"))
        assertNull(extractGitHubRepository("https://github.com/owner/repo/releases"))
    }

}
