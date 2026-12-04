package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadQueueSignatureIndexTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun migratesExistingRowsWithoutLosingHistoryAndSearchesByIndex() {
        val key = "a".repeat(64)
        val path = app.getDatabasePath("reivex_downloads.db").apply { parentFile?.mkdirs() }
        app.deleteDatabase(path.name)
        SQLiteDatabase.openOrCreateDatabase(path,null).use { db ->
            db.execSQL("CREATE TABLE native_downloads (id TEXT PRIMARY KEY NOT NULL, data TEXT NOT NULL)")
            db.execSQL("CREATE TABLE native_download_profiles (id TEXT PRIMARY KEY NOT NULL, secret TEXT NOT NULL)")
            for ((id,state) in listOf("failed" to "ERROR","active" to "WAITING","completed" to "COMPLETE")) {
                db.insertOrThrow("native_downloads",null,ContentValues().apply {
                    put("id",id)
                    put("data",JSONObject().put("id",id).put("state",state).put("signature",key).toString())
                })
            }
            db.execSQL("INSERT INTO native_downloads (id,data) VALUES ('legacy','{}')")
            db.execSQL("INSERT INTO native_download_profiles (id,secret) VALUES ('fixture','unchanged')")
            db.version = 1
        }
        ReiVexDownloadsDatabase(app).use { db ->
            db.read { connection ->
                assertEquals(2,connection.version)
                assertEquals("active",findExistingDownloadId(connection,key))
                connection.rawQuery("SELECT COUNT(*) FROM native_downloads",null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(4,it.getInt(0))
                }
                connection.rawQuery("SELECT secret FROM native_download_profiles WHERE id='fixture'",null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("unchanged",it.getString(0))
                }
                connection.rawQuery("EXPLAIN QUERY PLAN SELECT data FROM native_downloads WHERE signature=? ORDER BY rowid", arrayOf(key)).use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(it.columnCount-1).contains("native_download_signature"))
                }
            }
        }
        val store = DownloadStore(app)
        val newKey = "b".repeat(64)
        store.mutate("active") { it.put("signature",newKey) }
        ReiVexDownloadsDatabase(app).use { db ->
            db.read { connection ->
                assertEquals("completed",findExistingDownloadId(connection,key))
                assertEquals("active",findExistingDownloadId(connection,newKey))
            }
        }
    }
}
