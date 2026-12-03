package com.reivex.browser.projects

import com.reivex.browser.github.GithubRepo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ProjectGithubIssueLinkTest {
    @Test fun storesOnlyCanonicalReferenceAndDeduplicatesWithinEachActiveProject() {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(ProjectsDatabase.NAME)
        val db = ProjectsDatabase(app)
        try {
            val first = Project(name = "Primeiro")
            val second = Project(name = "Segundo")
            val archived = Project(name = "Arquivado", archived = true)
            listOf(first, second, archived).forEach(db::save)
            assertTrue(db.linkGithubIssue(first.id, GithubRepo("Dono", "Repo"), 42))
            assertFalse(db.linkGithubIssue(first.id, GithubRepo("dono", "repo"), 42))
            assertTrue(db.linkGithubIssue(second.id, GithubRepo("dono", "repo"), 42))
            assertThrows(IllegalArgumentException::class.java) {
                db.linkGithubIssue(archived.id, GithubRepo("dono", "repo"), 42)
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.linkGithubIssue(first.id, GithubRepo("dono", "../repo"), 42)
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.linkGithubIssue(first.id, GithubRepo("dono", "repo"), 0)
            }
            assertEquals(2, db.snapshot().entries.size)
            val link = db.entries(first.id).single()
            assertEquals(EntryKind.LINK, link.kind)
            assertEquals("https://github.com/dono/repo/issues/42", link.url)
            assertEquals("", link.body)
            assertEquals(listOf(link.id), db.search("dono/repo").mapNotNull { it.entryId }.filter { it == link.id })
            db.deleteEntry(link.id)
            assertTrue(db.entries(first.id).isEmpty())
        } finally {
            db.close()
            app.deleteDatabase(ProjectsDatabase.NAME)
        }
    }
}
