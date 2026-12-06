package com.reivex.browser.dashboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicGithubSearchTest {
    @Test fun queriesCannotOverrideThePublicRepositoryOrResourceType() {
        assertNull(PublicGithubSearchKind.COMMITS.url("fila", "not a repository"))
        val url = PublicGithubSearchKind.PULLS.url("Busca repo:Other/Other \"x\"", "owner/repo")
        assertEquals(listOf("search", "issues"), url?.pathSegments)
        assertEquals("repo:owner/repo is:pr \"Busca repo Other Other x\"", url?.queryParameter("q"))
        assertEquals("15", url?.queryParameter("per_page"))
    }

    @Test fun repositoriesCanBeSearchedWithoutARepoScopeButEmptyTermsAreNotSent() {
        assertEquals(listOf("search", "repositories"), PublicGithubSearchKind.REPOSITORIES.url("ReiVex", "")?.pathSegments)
        assertNull(PublicGithubSearchKind.REPOSITORIES.url("::", ""))
    }
}
