package com.reivex.browser.projects

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class ProjectsDatabaseTest {
    @Test fun editsPersistAndDeletionCascades() {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(ProjectsDatabase.NAME)
        val project = Project(name = "Vex", category = "Android")
        val task = ProjectEntry(projectId = project.id, kind = EntryKind.TASK, title = "Build", deadline = "2027-01-01")
        ProjectsDatabase(app).use { db ->
            db.save(project); db.save(task)
            db.save(project.copy(archived = true))
            db.save(task.copy(status = TaskStatus.DONE))
        }
        ProjectsDatabase(app).use { db ->
            assertEquals(project.copy(archived = true), db.projects().single())
            assertEquals(task.copy(status = TaskStatus.DONE), db.entries(project.id).single())
            assertEquals(0, db.summary().pendingTasks)
            db.deleteProject(project.id)
            assertTrue(db.entries(project.id).isEmpty())
            assertEquals(0, db.summary().total)
        }
    }

    @Test fun validatesLinksAndDatesBeforeStorage() {
        assertFalse(validProjectUrl("https://test.test@attacker.test/file"))
        assertFalse(validProjectUrl("javascript:alert(1)"))
        assertTrue(validProjectUrl("https://example.com/path?a=1"))
        assertFalse(validDeadline("2027-02-29"))
        assertTrue(validDeadline("2028-02-29"))
    }
}
