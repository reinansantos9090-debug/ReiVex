package com.reivex.browser.projects

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class ProjectsV2Test {
    @Test fun migrationPreservesRowsAndDoesNotInventCompletionDate() {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(ProjectsDatabase.NAME)
        val file = app.getDatabasePath(ProjectsDatabase.NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            ProjectsDatabase.createVersionOne(db)
            db.execSQL("INSERT INTO project VALUES('p','ReiVex','','','','','','','','','',0,0,1000)")
            db.execSQL("INSERT INTO project_entry VALUES('t','p','TASK','Arquivar','','','NORMAL','DONE','',2000)")
            db.version = 1
        }
        ProjectsDatabase(app).use { db ->
            assertEquals(Priority.NORMAL, db.projects().single().priority)
            assertTrue(db.projects().single().tags.isEmpty())
            assertEquals(TaskStatus.DONE, db.entries("p").single().status)
            assertNull(db.entries("p").single().completedAt)
        }
    }

    @Test fun snapshotReplacesAtomicallyAndRejectsOrphanedEntries() {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(ProjectsDatabase.NAME)
        ProjectsDatabase(app).use { db ->
            val existing = Project(name = "Existente")
            db.save(existing)
            val replacement = Project(name = "ReiVex", tags = listOf("Android"), priority = Priority.HIGH)
            val note = ProjectEntry(projectId = replacement.id, kind = EntryKind.NOTE, title = "Planejamento", body = "Tela inicial")
            val filter = SavedProjectFilter(name = "Tags", tag = "Android")
            val backup = ProjectsBackup(listOf(replacement), listOf(note), listOf(filter))
            assertThrows(IllegalArgumentException::class.java) {
                db.restore(backup.copy(entries = listOf(note.copy(projectId = existing.id))))
            }
            assertEquals(listOf(existing), db.projects())
            db.restore(backup)
            assertEquals(backup, db.snapshot())
            assertEquals(note.id, db.search("Tela").single().entryId)
            assertTrue(db.search("%").isEmpty())
        }
    }
}
