package com.reivex.browser.projects

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [28])
class ProjectActivityRankingTest {
    @Test fun migratesV2AndRanksRealDatedEventsWithCurrentTaskStatuses() {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(ProjectsDatabase.NAME)
        val file = app.getDatabasePath(ProjectsDatabase.NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            ProjectsDatabase.createVersionOne(db)
            ProjectsDatabase.migrateToVersionTwo(db)
            db.execSQL("INSERT INTO project (id,name,description,category,language,technology,repository,website,version,status,icon,favorite,archived,created) VALUES('a','Alpha','','','','','','','','','',0,0,5)")
            db.execSQL("INSERT INTO project_entry VALUES('old','a','TASK','Legacy completion','','','NORMAL','DONE','',7,NULL)")
            db.version = 2
        }
        // SQLiteOpenHelper does not implement AutoCloseable on API 28.
        val db = ProjectsDatabase(app)
        try {
            val beta = Project(name = "Beta", created = 5)
            val archived = Project(name = "Archived", archived = true, created = 5)
            db.save(beta)
            db.save(archived)
            db.save(ProjectEntry(projectId = "a", kind = EntryKind.TASK, title = "New and finished",
                created = 100, status = TaskStatus.DONE, completedAt = 200))
            db.save(ProjectEntry(projectId = "a", kind = EntryKind.TASK, title = "Old and blocked",
                created = 99, status = TaskStatus.BLOCKED))
            db.save(ProjectEntry(projectId = "a", kind = EntryKind.TASK, title = "Outside window",
                created = 201, status = TaskStatus.REVIEW))
            db.save(ProjectEntry(projectId = beta.id, kind = EntryKind.TASK, title = "In progress",
                created = 160, status = TaskStatus.DOING))
            db.save(ProjectEntry(projectId = beta.id, kind = EntryKind.NOTE, title = "Not a task", created = 170))
            db.save(ProjectEntry(projectId = archived.id, kind = EntryKind.TASK, title = "Archive excluded", created = 190))
            val results = db.activityRanking(100, 200, limit = 5)
            assertEquals(listOf("a", beta.id), results.map { it.projectId })
            assertEquals(listOf(2, 1), results.map { it.eventCount })
            assertEquals(2, results.first().pendingTasks)
            assertEquals(listOf(0, 0, 1, 2, 1), results.first().statuses)
            assertEquals(1, db.activityRanking(100, 200, limit = 1).size)
            assertTrue(db.activityRanking(1_000, 2_000, limit = 5).isEmpty())
            assertNull(db.entries("a").first { it.id == "old" }.completedAt)
            val indexes = db.readableDatabase.rawQuery("PRAGMA index_list(project_entry)", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
            }
            assertTrue("project_task_created" in indexes)
            assertTrue("project_task_completed" in indexes)
        } finally {
            db.close()
            app.deleteDatabase(ProjectsDatabase.NAME)
        }
    }
}
