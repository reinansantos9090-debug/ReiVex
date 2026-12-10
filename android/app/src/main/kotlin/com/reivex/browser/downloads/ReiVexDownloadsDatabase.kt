package com.reivex.browser.downloads

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Private database for ReiVex's download queue and saved per-link credentials. */
internal class ReiVexDownloadsDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "reivex_downloads.db", null, 2) {

    companion object {
        private var processInstance: ReiVexDownloadsDatabase? = null
        private var application: Context? = null

        @Synchronized
        fun shared(context: Context): ReiVexDownloadsDatabase {
            val app = context.applicationContext
            return processInstance?.takeIf { application === app } ?: ReiVexDownloadsDatabase(app).also {
                application = app
                processInstance = it
            }
        }
    }

    private val commits = MutableStateFlow(0L)
    internal val changes = commits.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE native_downloads (id TEXT PRIMARY KEY NOT NULL, data TEXT NOT NULL, signature TEXT)")
        db.execSQL("CREATE TABLE native_download_profiles (id TEXT PRIMARY KEY NOT NULL, secret TEXT NOT NULL)")
        createSignatureIndex(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE native_downloads ADD COLUMN signature TEXT")
            // Read/write only the already-stored hash. Do not decrypt, rename,
            // requeue or remove any old entry, including incomplete records.
            db.rawQuery("SELECT id, data FROM native_downloads ORDER BY rowid", null).use { rows ->
                while (rows.moveToNext()) {
                    val signature = runCatching {
                        queueSignature(JSONObject(rows.getString(1)))
                    }.getOrNull() ?: continue
                    val values = ContentValues(1).apply { put("signature", signature) }
                    db.update("native_downloads", values, "id=?", arrayOf(rows.getString(0)))
                }
            }
            createSignatureIndex(db)
        }
    }

    private fun createSignatureIndex(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX native_download_signature ON native_downloads(signature)")
    }

    fun <T> read(block: (SQLiteDatabase) -> T): T = block(readableDatabase)

    fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        val nested = db.inTransaction()
        db.beginTransaction()
        val result = try {
            block(db).also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
        if (!nested) commits.update { it + 1 }
        return result
    }
}

private val sha256Hex = Regex("[0-9a-f]{64}")

internal fun queueSignature(data: JSONObject): String? =
    data.optString("signature").takeIf { !data.optBoolean(DOWNLOAD_EXPLICIT_COPY) && sha256Hex.matches(it) }

internal fun findExistingDownloadId(connection: SQLiteDatabase, signature: String): String? =
    connection.rawQuery(
        "SELECT id, data FROM native_downloads WHERE signature=? ORDER BY rowid", arrayOf(signature),
    ).use { rows ->
        while (rows.moveToNext()) {
            val item = JSONObject(rows.getString(1))
            if (BrowserPackageDuplicateAdvisory.queueStateCanBeReused(item.optString("state"))) {
                return@use rows.getString(0)
            }
        }
        null
    }
