package com.reivex.browser.activity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.withLock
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

internal val downloadActivityKinds = setOf(ActivityKind.DOWNLOAD, ActivityKind.BROWSER)

private fun activitySelection(kinds: Set<ActivityKind>?): Pair<String?, Array<String>?> = when {
    kinds == null -> null to null
    kinds.isEmpty() -> "0" to null
    else -> {
        val args = kinds.map(ActivityKind::name).toTypedArray()
        "kind IN (${List(args.size) { "?" }.joinToString(",")})" to args
    }
}

class ActivityRepository private constructor(context: Context) {
    private val db = object : SQLiteOpenHelper(context, "reivex_activity.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE events (event_key TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL, detail TEXT NOT NULL, occurred INTEGER NOT NULL, is_read INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX events_date ON events(occurred DESC, event_key DESC)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    private val version = MutableStateFlow(0L)
    private val prefs = context.getSharedPreferences("reivex_activity_recording", Context.MODE_PRIVATE)
    private val recording = MutableStateFlow(readRecording())
    val enabledKinds = recording.asStateFlow()
    private val writeLock = kotlinx.coroutines.sync.Mutex()

    private fun readRecording(): Set<ActivityKind> {
        if (!prefs.contains("enabled")) return ActivityKind.entries.toSet()
        val stored = prefs.getStringSet("enabled", emptySet()).orEmpty()
        return ActivityKind.entries.filterTo(mutableSetOf()) { it.name in stored }
    }

    suspend fun setRecording(kinds: Set<ActivityKind>): Boolean = withContext(Dispatchers.IO) {
        writeLock.withLock {
            val copy = kinds.toSet()
            val saved = prefs.edit().putStringSet("enabled", copy.mapTo(mutableSetOf()) { it.name }).commit()
            if (saved) recording.value = copy
            saved
        }
    }

    fun observe(kinds: Set<ActivityKind>? = null): Flow<List<ActivityEvent>> = version.map {
        val (where, args) = activitySelection(kinds)
        db.readableDatabase.query("events", null, where, args, null, null, "occurred DESC, event_key DESC", "1000").use { cursor ->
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
        writeLock.withLock {
            if (event.kind !in recording.value) return@withLock false
            val database = db.writableDatabase
            val row = database.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            if (row == -1L) return@withLock false
            if (row % 64L == 0L) database.execSQL(
                "DELETE FROM events WHERE event_key IN (SELECT event_key FROM events ORDER BY occurred DESC, event_key DESC LIMIT -1 OFFSET 1024)"
            )
            version.update { it + 1 }
            true
        }
    }

    suspend fun markRead(key: String) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put("is_read", 1) }
        db.writableDatabase.update("events", values, "event_key = ?", arrayOf(key))
        version.update { it + 1 }
    }

    suspend fun clear(kinds: Set<ActivityKind>? = null) = withContext(Dispatchers.IO) {
        val (where, args) = activitySelection(kinds)
        db.writableDatabase.delete("events", where, args)
        version.update { it + 1 }
    }

    companion object {
        @Volatile private var instance: ActivityRepository? = null
        fun get(context: Context): ActivityRepository = instance ?: synchronized(this) {
            instance ?: ActivityRepository(context.applicationContext).also { instance = it }
        }
    }
}
