package com.reivex.browser.projects

import com.reivex.browser.github.GithubRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectGithubPreviewTest {
    @Test fun previewRequestsAreBoundedAndIssueFeedDoesNotContainPulls() {
        val routes = ProjectGithubFeed.entries.map { it.endpoint(GithubRepo("owner", "demo")) }
        assertEquals(listOf("commits", "pulls", "issues"), routes.map { it.pathSegments.last() })
        assertEquals(listOf("3", "3", "8"), routes.map { it.queryParameter("per_page") })
        assertEquals(3, ProjectGithubFeed.ISSUES.displayLimit)
        assertEquals("open", routes.last().queryParameter("state"))
    }

    @Test fun userProvidedOrMismatchedLinksCannotBecomePreviewLinks() {
        val repo = GithubRepo("owner", "demo")
        val url = "https://github.com/Owner/Demo/issues/123"
        assertEquals(url, projectGithubLink(repo, ProjectGithubFeed.ISSUES, url))
        assertNull(projectGithubLink(repo, ProjectGithubFeed.ISSUES, url + "?secret=never"))
        assertNull(projectGithubLink(repo, ProjectGithubFeed.ISSUES, url.replace("Demo", "other")))
        assertNull(projectGithubLink(repo, ProjectGithubFeed.PULLS, url))
        assertNull(projectGithubLink(repo, ProjectGithubFeed.ISSUES, url.replace("github.com", "github.com.fake.test")))
    }
}
