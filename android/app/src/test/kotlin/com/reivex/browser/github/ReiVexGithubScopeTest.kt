package com.reivex.browser.github

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReiVexGithubScopeTest {
    @Test fun repositoryParsingRejectsURLsAndTraversal() {
        assertEquals("me/proj.test", GithubRepo.parse(" me/proj.test ")?.fullName)
        listOf("me/..", "me/.", "me/repos/unrelated", "https://github.com/me/proj", "me/proj?token",
            "me%2Fother/proj", "me/", "/proj").forEach { assertNull(it, GithubRepo.parse(it)) }
    }

    @Test fun projectLinksOnlyAcceptFirstPartyRepositoryRoot() {
        assertEquals("owner/project", GithubRepo.projectLink("https://github.com/owner/project.git")?.fullName)
        assertEquals("owner/project", GithubRepo.projectLink("https://github.com/owner/project/")?.fullName)
        listOf("http://github.com/owner/project", "https://github.com.evil.org/owner/project",
            "https://github.com/owner/project/issues", "https://alice@github.com/owner/project",
            "https://github.com/owner/project?token=secret", "https://github.com/owner/a%2Fb",
            "https://github.com:8443/owner/project").forEach { assertNull(it, GithubRepo.projectLink(it)) }
    }

    @Test fun refSegmentsDoNotCreateNewPaths() {
        val url = GithubUrls.api("repos", "me", "proj", "compare", "feat/foo...dev/bar")
        assertEquals(listOf("repos", "me", "proj", "compare", "feat/foo...dev/bar"), url.pathSegments)
        assertTrue(url.encodedPath.endsWith("/feat%2Ffoo...dev%2Fbar"))
    }

    @Test fun nextLinksAreFirstPartyAndNotTheSamePage() {
        val origin = "https://api.github.com/repos/me/proj/commits?page=1".toHttpUrl()
        val next = "https://api.github.com/repositories/123/commits?page=2"
        assertEquals(next, GithubUrls.next("<$next>; rel=\"next\"", origin)?.toString())
        assertNull(GithubUrls.next("<$origin>; rel=\"next\"", origin))
        assertNull(GithubUrls.next("<https://api.github.com.example.org/next>; rel=\"next\"", origin))
        assertNull(GithubUrls.next("<https://api.github.com:444/next>; rel=\"next\"", origin))
        assertNull(GithubUrls.next("<$next>; rel=\"last\"", origin))
    }

    @Test fun rejectsSuspiciousApiAndBrowserDestinations() {
        assertFalse(GithubUrls.isApi("https://account@api.github.com/test".toHttpUrl()))
        assertFalse(GithubUrls.isApi("http://api.github.com/test".toHttpUrl()))
        assertNull(GithubUrls.web("https://github.com.evil.test/login/device"))
        assertNull(GithubUrls.web("https://github.com@evil.test/login/device"))
        assertEquals("https://github.com/login/device", GithubUrls.web("https://github.com/login/device"))
    }
}
