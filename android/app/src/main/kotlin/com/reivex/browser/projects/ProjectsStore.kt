package com.reivex.browser.projects

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class Project(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val description: String = "",
    val category: String = "",
    val language: String = "",
    val technology: String = "",
    val repository: String = "",
    val website: String = "",
    val version: String = "",
    val status: String = "",
    val icon: String = "",
    val favorite: Boolean = false,
    val archived: Boolean = false,
    val created: Long = System.currentTimeMillis(),
)

enum class EntryKind(val label: String) { TASK("Tarefa"), NOTE("Anotação"), DOC("Documento"), LINK("Link") }
enum class Priority(val label: String) { LOW("Baixa"), NORMAL("Normal"), HIGH("Alta") }
enum class TaskStatus(val label: String) {
    TODO("A fazer"), DOING("Em andamento"), REVIEW("Em revisão"), DONE("Concluída"), BLOCKED("Bloqueada")
}

data class ProjectEntry(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val kind: EntryKind,
    val title: String = "",
    val body: String = "",
    val url: String = "",
    val priority: Priority = Priority.NORMAL,
    val status: TaskStatus = TaskStatus.TODO,
    val deadline: String = "",
    val created: Long = System.currentTimeMillis(),
)

data class ProjectSummary(val total: Int, val active: Int, val archived: Int, val pendingTasks: Int)

fun validProjectUrl(value: String): Boolean = value.isBlank() || runCatching {
    val uri = URI(value.trim())
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}.getOrDefault(false)
fun validDeadline(value: String): Boolean = value.isBlank() || runCatching {
    Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value) &&
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(value) != null
}.getOrDefault(false)

internal class ProjectsDatabase(context: Context) : SQLiteOpenHelper(context, NAME, null, 1) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE project (
            id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, description TEXT NOT NULL, category TEXT NOT NULL,
            language TEXT NOT NULL, technology TEXT NOT NULL, repository TEXT NOT NULL, website TEXT NOT NULL,
            version TEXT NOT NULL, status TEXT NOT NULL, icon TEXT NOT NULL,
            favorite INTEGER NOT NULL, archived INTEGER NOT NULL, created INTEGER NOT NULL
        )""")
        db.execSQL("""CREATE TABLE project_entry (
            id TEXT PRIMARY KEY NOT NULL, project_id TEXT NOT NULL REFERENCES project(id) ON DELETE CASCADE,
            kind TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, url TEXT NOT NULL, priority TEXT NOT NULL,
            status TEXT NOT NULL, deadline TEXT NOT NULL, created INTEGER NOT NULL
        )""")
        db.execSQL("CREATE INDEX project_entry_parent ON project_entry(project_id, created)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Missing Projects database migration $oldVersion → $newVersion")
    }

    fun projects(): List<Project> = readableDatabase.rawQuery(
        "SELECT * FROM project ORDER BY created DESC, id", null
    ).use { c -> buildList { while (c.moveToNext()) add(c.toProject()) } }

    fun entries(projectId: String): List<ProjectEntry> = readableDatabase.rawQuery(
        "SELECT * FROM project_entry WHERE project_id = ? ORDER BY created DESC, id", arrayOf(projectId)
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(ProjectEntry(
                c.string("id"), c.string("project_id"), EntryKind.valueOf(c.string("kind")),
                c.string("title"), c.string("body"), c.string("url"), Priority.valueOf(c.string("priority")),
                TaskStatus.valueOf(c.string("status")), c.string("deadline"), c.number("created")
            ))
        }
    }

    fun summary(): ProjectSummary = readableDatabase.rawQuery(
        """SELECT count(*), count(CASE WHEN archived = 0 THEN 1 END),
           count(CASE WHEN archived = 1 THEN 1 END),
           (SELECT count(*) FROM project_entry e JOIN project p ON p.id = e.project_id
            WHERE e.kind = 'TASK' AND e.status != 'DONE' AND p.archived = 0)
           FROM project""", null
    ).use { c -> c.moveToFirst(); ProjectSummary(c.getInt(0), c.getInt(1), c.getInt(2), c.getInt(3)) }

    fun save(project: Project) {
        require(project.name.isNotBlank() && validProjectUrl(project.website) && validProjectUrl(project.repository))
        val values = ContentValues().apply {
            put("id", project.id); put("name", project.name.trim()); put("description", project.description)
            put("category", project.category.trim()); put("language", project.language); put("technology", project.technology)
            put("repository", project.repository.trim()); put("website", project.website.trim()); put("version", project.version)
            put("status", project.status); put("icon", project.icon); put("favorite", project.favorite)
            put("archived", project.archived); put("created", project.created)
        }
        upsert("project", project.id, values)
    }

    fun save(entry: ProjectEntry) {
        require(entry.title.isNotBlank() && validProjectUrl(entry.url) && validDeadline(entry.deadline))
        require(entry.kind != EntryKind.LINK || entry.url.isNotBlank())
        val values = ContentValues().apply {
            put("id", entry.id); put("project_id", entry.projectId); put("kind", entry.kind.name)
            put("title", entry.title.trim()); put("body", entry.body); put("url", entry.url.trim())
            put("priority", entry.priority.name); put("status", entry.status.name)
            put("deadline", entry.deadline); put("created", entry.created)
        }
        upsert("project_entry", entry.id, values)
    }

    // INSERT OR REPLACE would delete the parent and cascade to its entries.
    private fun upsert(table: String, id: String, values: ContentValues) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (db.update(table, values, "id = ?", arrayOf(id)) == 0) db.insertOrThrow(table, null, values)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun deleteProject(id: String) { writableDatabase.delete("project", "id = ?", arrayOf(id)) }
    fun deleteEntry(id: String) { writableDatabase.delete("project_entry", "id = ?", arrayOf(id)) }

    private fun Cursor.toProject(): Project = Project(
        string("id"), string("name"), string("description"), string("category"), string("language"),
        string("technology"), string("repository"), string("website"), string("version"), string("status"),
        string("icon"), number("favorite") != 0L, number("archived") != 0L, number("created")
    )
    private fun Cursor.string(column: String) = getString(getColumnIndexOrThrow(column))
    private fun Cursor.number(column: String) = getLong(getColumnIndexOrThrow(column))

    companion object { const val NAME = "reivex_projects.db" }
}

class ProjectsStore private constructor(context: Context) {
    private val db = ProjectsDatabase(context.applicationContext)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val records = MutableStateFlow<ProjectsSnapshot?>(null)
    private val readError = MutableStateFlow(false)
    val loadFailed = readError.asStateFlow()
    val summaries: StateFlow<ProjectSummary?> = records.map { it?.summary }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val loadedProjects: StateFlow<List<Project>?> = records.map { it?.projects }
        .stateIn(scope, SharingStarted.Eagerly, null)
    val projects: StateFlow<List<Project>> = records.map { it?.projects.orEmpty() }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val revision = MutableStateFlow(0L)

    init { scope.launch { refresh() } }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { publish() } catch (e: android.database.SQLException) { readError.value = true }
        }
    }

    suspend fun project(id: String): Project? = withContext(Dispatchers.IO) {
        mutex.withLock { db.projects().firstOrNull { it.id == id } }
    }

    fun entries(projectId: String) = revision.map {
        withContext(Dispatchers.IO) { mutex.withLock { db.entries(projectId) } }
    }

    suspend fun save(project: Project) = change { db.save(project) }
    suspend fun save(entry: ProjectEntry) = change { db.save(entry) }
    suspend fun deleteProject(id: String) = change { db.deleteProject(id) }
    suspend fun deleteEntry(id: String) = change { db.deleteEntry(id) }
    private suspend fun change(action: () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock { action(); publish() }
    }

    private fun publish() {
        records.value = ProjectsSnapshot(db.projects(), db.summary())
        revision.value += 1
        readError.value = false
    }

    private data class ProjectsSnapshot(val projects: List<Project>, val summary: ProjectSummary)

    companion object {
        @Volatile private var instance: ProjectsStore? = null
        fun get(context: Context): ProjectsStore = instance ?: synchronized(this) {
            instance ?: ProjectsStore(context).also { instance = it }
        }
    }
}
