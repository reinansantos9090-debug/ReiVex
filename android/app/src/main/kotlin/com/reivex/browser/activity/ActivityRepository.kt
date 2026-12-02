package com.reivex.browser.activity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

enum class ActivityKind(val label: String) {
    DOWNLOAD("Downloads"), BROWSER("Navegador"), PROJECT("Projetos"), GITHUB("GitHub"),
    UPDATE("Atualizações")
}

/** Domain producers supply a stable key per real transition. No private browsing, secrets, or signed URLs. */
data class ActivityEvent(
    val key: String,
    val kind: ActivityKind,
    val title: String,
    val detail: String = "",
    val occurredAt: Long = System.currentTimeMillis(),
    val isRead: Boolean = false,
)

class ActivityRepository private constructor(context: Context) {
    private val db = object : SQLiteOpenHelper(context, "reivex_activity.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE events (event_key TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL, detail TEXT NOT NULL, occurred INTEGER NOT NULL, is_read INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX events_date ON events(occurred DESC, event_key DESC)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    private val version = MutableStateFlow(0L)

    fun observe(): Flow<List<ActivityEvent>> = version.map {
        db.readableDatabase.query("events", null, null, null, null, null, "occurred DESC, event_key DESC", "1000").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val kind = runCatching { ActivityKind.valueOf(cursor.getString(1)) }.getOrNull() ?: continue
                    add(ActivityEvent(cursor.getString(0), kind, cursor.getString(2), cursor.getString(3),
                        cursor.getLong(4), cursor.getInt(5) != 0))
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun record(event: ActivityEvent): Boolean = withContext(Dispatchers.IO) {
        if (event.key.isBlank() || event.key.length > 256 || event.title.isBlank()) return@withContext false
        val values = ContentValues().apply {
            put("event_key", event.key)
            put("kind", event.kind.name)
            put("title", event.title.take(160))
            put("detail", event.detail.take(1500))
            put("occurred", event.occurredAt)
            put("is_read", if (event.isRead) 1 else 0)
        }
        (db.writableDatabase.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L)
            .also { if (it) version.update { value -> value + 1 } }
    }

    suspend fun markRead(key: String) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put("is_read", 1) }
        db.writableDatabase.update("events", values, "event_key = ?", arrayOf(key))
        version.update { it + 1 }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        db.writableDatabase.delete("events", null, null)
        version.update { it + 1 }
    }

    companion object {
        @Volatile private var instance: ActivityRepository? = null
        fun get(context: Context): ActivityRepository = instance ?: synchronized(this) {
            instance ?: ActivityRepository(context.applicationContext).also { instance = it }
        }
    }
}
