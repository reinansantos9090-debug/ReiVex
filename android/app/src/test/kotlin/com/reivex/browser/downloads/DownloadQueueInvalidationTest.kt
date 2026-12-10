package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadQueueInvalidationTest {
    @Test fun successfulOuterTransactionSignalsReadersAndAReadDoesNot() {
        val db = ReiVexDownloadsDatabase.shared(RuntimeEnvironment.getApplication())
        val changes = db.changes
        val before = changes.value
        db.read { it.version }
        assertEquals(before, changes.value)
        db.transaction { sql ->
            sql.insertOrThrow("native_downloads", null, ContentValues().apply {
                put("id", "fixture")
                put("data", """{"state":"COMPLETE"}""")
            })
        }
        assertEquals(before + 1, changes.value)
    }

    @Test fun rollbackDoesNotSignalReaders() {
        val db = ReiVexDownloadsDatabase.shared(RuntimeEnvironment.getApplication())
        val before = db.changes.value
        assertTrue(runCatching { db.transaction { error("fixture rollback") } }.isFailure)
        assertEquals(before, db.changes.value)
    }
}
