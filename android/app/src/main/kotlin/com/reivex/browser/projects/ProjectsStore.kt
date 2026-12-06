package com.reivex.browser.projects

import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog
import com.reivex.browser.github.GithubRepo
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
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
    val tags: List<String> = emptyList(),
    val priority: Priority = Priority.NORMAL,
    val sortOrder: Int = 0,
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
    val completedAt: Long? = null,
)

data class ProjectSummary(val total: Int, val active: Int, val archived: Int, val pendingTasks: Int)

enum class ProjectSort(val label: String) { RECENT("Recentes"), NAME("Nome"), PRIORITY("Prioridade"), CUSTOM("Personalizada") }

data class SavedProjectFilter(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val query: String = "",
    val view: String = "Ativos",
    val category: String = "",
    val tag: String = "",
    val order: ProjectSort = ProjectSort.RECENT,
)
data class ProjectsBackup(
    val projects: List<Project>,
    val entries: List<ProjectEntry>,
    val filters: List<SavedProjectFilter>,
)
data class ProjectSearchHit(val projectId: String, val entryId: String?, val title: String, val description: String, val kind: EntryKind?)
internal val projectViews = listOf("Ativos", "Arquivados", "Favoritos", "Todos")

private fun validateProject(p: Project) {
    require(p.id.isNotBlank() && p.name.isNotBlank() && validProjectUrl(p.website) && validProjectUrl(p.repository))
    require(p.tags.size <= 32 && p.tags.all { it.isNotBlank() && it.length <= 50 } && p.sortOrder in 0..999999)
}
private fun validateEntry(e: ProjectEntry) {
    require(e.id.isNotBlank() && e.title.isNotBlank() && validProjectUrl(e.url) && validDeadline(e.deadline))
    require(e.kind != EntryKind.LINK || e.url.isNotBlank())
    require(e.completedAt == null || (e.kind == EntryKind.TASK && e.status == TaskStatus.DONE && e.completedAt >= e.created))
}
private fun validateFilter(f: SavedProjectFilter) {
    require(f.id.isNotBlank() && f.name.isNotBlank() && f.name.length <= 80 && f.view in projectViews)
}

fun validProjectUrl(value: String): Boolean = value.isBlank() || runCatching {
    val uri = URI(value.trim())
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}.getOrDefault(false)
fun validDeadline(value: String): Boolean = value.isBlank() || runCatching {
    Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value) &&
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(value) != null
}.getOrDefault(false)

internal class ProjectsDatabase(context: Context) : SQLiteOpenHelper(context, NAME, null, 3) {
    override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

    override fun onCreate(db: SQLiteDatabase) {
        createVersionOne(db)
        migrateToVersionTwo(db)
        createActivityIndexes(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..2 && newVersion == 3) { "Missing Projects migration $oldVersion → $newVersion" }
        if (oldVersion == 1) migrateToVersionTwo(db)
        createActivityIndexes(db)
    }

    private fun createActivityIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX project_task_created ON project_entry(created, project_id) WHERE kind = 'TASK'")
        db.execSQL("CREATE INDEX project_task_completed ON project_entry(completed_at, project_id) WHERE kind = 'TASK' AND completed_at IS NOT NULL")
    }

    fun projects(): List<Project> = readableDatabase.rawQuery(
        "SELECT * FROM project ORDER BY created DESC, id", null
    ).use { c -> buildList { while (c.moveToNext()) add(c.toProject()) } }

    fun entries(projectId: String? = null): List<ProjectEntry> = readableDatabase.query(
        "project_entry", null, projectId?.let { "project_id = ?" }, projectId?.let { arrayOf(it) },
        null, null, "created DESC, id"
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(ProjectEntry(
                c.string("id"), c.string("project_id"), EntryKind.valueOf(c.string("kind")),
                c.string("title"), c.string("body"), c.string("url"), Priority.valueOf(c.string("priority")),
                TaskStatus.valueOf(c.string("status")), c.string("deadline"), c.number("created"), c.nullNumber("completed_at")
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

    fun activityRanking(start: Long, end: Long, limit: Int): List<ProjectActivityRank> {
        require(start <= end)
        return readableDatabase.rawQuery(
            """WITH event AS (
                SELECT project_id, created AS happened, 1 AS opened, 0 AS finished
                  FROM project_entry
                 WHERE kind = 'TASK' AND created BETWEEN ? AND ?
                UNION ALL
                SELECT project_id, completed_at AS happened, 0 AS opened, 1 AS finished
                  FROM project_entry
                 WHERE kind = 'TASK' AND completed_at IS NOT NULL AND completed_at BETWEEN ? AND ?
            ), top AS (
                SELECT p.id, p.name, sum(event.opened) AS opened, sum(event.finished) AS finished,
                       count(*) AS activity, max(event.happened) AS last_event
                  FROM event JOIN project p ON p.id = event.project_id
                 WHERE p.archived = 0
                 GROUP BY p.id, p.name
                 ORDER BY activity DESC, last_event DESC, p.name COLLATE NOCASE, p.id
                 LIMIT ?
            )
            SELECT top.id, top.name, top.opened, top.finished,
                   sum(CASE WHEN e.status = 'TODO' THEN 1 ELSE 0 END),
                   sum(CASE WHEN e.status = 'DOING' THEN 1 ELSE 0 END),
                   sum(CASE WHEN e.status = 'REVIEW' THEN 1 ELSE 0 END),
                   sum(CASE WHEN e.status = 'DONE' THEN 1 ELSE 0 END),
                   sum(CASE WHEN e.status = 'BLOCKED' THEN 1 ELSE 0 END)
              FROM top LEFT JOIN project_entry e ON e.project_id = top.id AND e.kind = 'TASK'
             GROUP BY top.id, top.name, top.opened, top.finished, top.activity, top.last_event
             ORDER BY top.activity DESC, top.last_event DESC, top.name COLLATE NOCASE, top.id""",
            arrayOf(start.toString(), end.toString(), start.toString(), end.toString(), limit.coerceIn(1, 10).toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(ProjectActivityRank(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3),
                    (4..8).map(c::getInt)))
            }
        }
    }

    fun save(project: Project) {
        validateProject(project)
        val values = ContentValues().apply {
            put("id", project.id); put("name", project.name.trim()); put("description", project.description)
            put("category", project.category.trim()); put("language", project.language); put("technology", project.technology)
            put("repository", project.repository.trim()); put("website", project.website.trim()); put("version", project.version)
            put("status", project.status); put("icon", project.icon); put("favorite", project.favorite)
            put("archived", project.archived); put("created", project.created)
            put("tags", JSONArray(project.tags).toString()); put("priority", project.priority.name); put("sort_order", project.sortOrder)
        }
        upsert("project", project.id, values)
    }

    fun save(entry: ProjectEntry) {
        validateEntry(entry)
        val values = ContentValues().apply {
            put("id", entry.id); put("project_id", entry.projectId); put("kind", entry.kind.name)
            put("title", entry.title.trim()); put("body", entry.body); put("url", entry.url.trim())
            put("priority", entry.priority.name); put("status", entry.status.name)
            put("deadline", entry.deadline); put("created", entry.created)
            put("completed_at", entry.completedAt)
        }
        upsert("project_entry", entry.id, values)
    }

    fun filters(): List<SavedProjectFilter> = readableDatabase.rawQuery(
        "SELECT * FROM project_filter ORDER BY name COLLATE NOCASE, id", null
    ).use { c ->
        buildList { while (c.moveToNext()) add(SavedProjectFilter(
            c.string("id"), c.string("name"), c.string("query"), c.string("view"),
            c.string("category"), c.string("tag"), ProjectSort.valueOf(c.string("sort_order"))
        )) }
    }

    fun save(filter: SavedProjectFilter) {
        validateFilter(filter)
        val values = ContentValues().apply {
            put("id", filter.id); put("name", filter.name.trim()); put("query", filter.query)
            put("view", filter.view); put("category", filter.category); put("tag", filter.tag)
            put("sort_order", filter.order.name)
        }
        upsert("project_filter", filter.id, values)
    }

    fun deleteFilter(id: String) { writableDatabase.delete("project_filter", "id = ?", arrayOf(id)) }

    fun search(query: String, limit: Int = 30): List<ProjectSearchHit> {
        val clean = query.trim().take(160)
        if (clean.isEmpty()) return emptyList()
        // Escape LIKE metacharacters; args remain bound and only a small result window is returned.
        val term = "%" + clean.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
        return readableDatabase.rawQuery(
            """SELECT project_id, entry_id, title, detail, kind FROM (
                SELECT id AS project_id, NULL AS entry_id, name AS title, substr(description, 1, 200) AS detail,
                       NULL AS kind, created FROM project
                WHERE name LIKE ? ESCAPE '!' OR description LIKE ? ESCAPE '!' OR category LIKE ? ESCAPE '!'
                   OR language LIKE ? ESCAPE '!' OR technology LIKE ? ESCAPE '!' OR tags LIKE ? ESCAPE '!'
                UNION ALL
                SELECT e.project_id, e.id, e.title, p.name, e.kind, e.created FROM project_entry e
                    JOIN project p ON p.id = e.project_id
                WHERE e.title LIKE ? ESCAPE '!' OR e.body LIKE ? ESCAPE '!'
            ) ORDER BY created DESC, project_id, entry_id LIMIT ?""",
            Array(9) { if (it == 8) limit.coerceIn(1, 100).toString() else term },
        ).use { c -> buildList {
            while (c.moveToNext()) add(ProjectSearchHit(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                c.getString(4)?.let { EntryKind.valueOf(it) }))
        } }
    }

    /** The caller supplies an explicitly selected public issue. Store a link, never issue content. */
    fun linkGithubIssue(projectId: String, repo: GithubRepo, number: Int): Boolean {
        require(number > 0 && GithubRepo.parse(repo.fullName) != null)
        require(readableDatabase.rawQuery("SELECT 1 FROM project WHERE id = ? AND archived = 0",
            arrayOf(projectId)).use { it.moveToFirst() })
        val fullName = repo.fullName.lowercase(Locale.ROOT)
        val url = "https://github.com/$fullName/issues/$number"
        val exists = readableDatabase.rawQuery(
            "SELECT 1 FROM project_entry WHERE project_id = ? AND kind = 'LINK' AND rtrim(url, '/') = ? COLLATE NOCASE LIMIT 1",
            arrayOf(projectId, url),
        ).use { it.moveToFirst() }
        if (exists) return false
        save(ProjectEntry(projectId = projectId, kind = EntryKind.LINK, title = "Issue $fullName #$number", url = url))
        return true
    }

    fun snapshot(): ProjectsBackup = transaction { ProjectsBackup(projects(), entries(), filters()) }

    fun updateBackup(transform: (ProjectsBackup) -> ProjectsBackup) = transaction {
        restore(transform(ProjectsBackup(projects(), entries(), filters())))
    }

    fun restore(value: ProjectsBackup) {
        require(value.projects.size <= 10000 && value.entries.size <= 100000 && value.filters.size <= 1000)
        val ids = value.projects.map { it.id }.toHashSet()
        require(ids.size == value.projects.size && value.entries.map { it.id }.toSet().size == value.entries.size &&
            value.filters.map { it.id }.toSet().size == value.filters.size && value.entries.all { it.projectId in ids })
        value.projects.forEach(::validateProject)
        value.entries.forEach(::validateEntry)
        value.filters.forEach(::validateFilter)
        transaction {
            writableDatabase.delete("project", null, null)
            writableDatabase.delete("project_filter", null, null)
            value.projects.forEach(::save)
            value.entries.forEach(::save)
            value.filters.forEach(::save)
        }
    }

    private fun <T> transaction(action: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { return action().also { db.setTransactionSuccessful() } }
        finally { db.endTransaction() }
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
        string("icon"), number("favorite") != 0L, number("archived") != 0L, number("created"),
        JSONArray(string("tags")).let { array -> List(array.length()) { array.getString(it) } },
        Priority.valueOf(string("priority")), number("sort_order").toInt()
    )
    private fun Cursor.string(column: String) = getString(getColumnIndexOrThrow(column))
    private fun Cursor.number(column: String) = getLong(getColumnIndexOrThrow(column))

    private fun Cursor.nullNumber(column: String): Long? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it) }

    companion object {
        const val NAME = "reivex_projects.db"
        internal fun migrateToVersionTwo(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE project ADD COLUMN tags TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE project ADD COLUMN priority TEXT NOT NULL DEFAULT 'NORMAL'")
            db.execSQL("ALTER TABLE project ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE project_entry ADD COLUMN completed_at INTEGER")
            db.execSQL("""CREATE TABLE project_filter (
                id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, query TEXT NOT NULL, view TEXT NOT NULL,
                category TEXT NOT NULL, tag TEXT NOT NULL, sort_order TEXT NOT NULL
            )""")
        }

        internal fun createVersionOne(db: SQLiteDatabase) {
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
    }
}

class ProjectsStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val db = ProjectsDatabase(app)
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val records = MutableStateFlow<ProjectsSnapshot?>(null)
    private val readError = MutableStateFlow(false)
    val loadFailed = readError.asStateFlow()
    private val savedFilters = MutableStateFlow<List<SavedProjectFilter>>(emptyList())
    val filters = savedFilters.asStateFlow()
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

    suspend fun save(project: Project) = change {
        val previous = records.value?.projects?.firstOrNull { it.id == project.id }
        db.save(project)
        val title = when {
            previous == null -> "Projeto criado"
            !previous.archived && project.archived -> "Projeto arquivado"
            else -> "Projeto editado"
        }
        LocalActivityLog.record(app, ActivityKind.PROJECT, title)
    }
    suspend fun save(entry: ProjectEntry) = change {
        val done = entry.kind == EntryKind.TASK && entry.status == TaskStatus.DONE
        val previous = db.entries(entry.projectId).firstOrNull { it.id == entry.id }
        val timestamp = if (done) {
            if (previous?.status == TaskStatus.DONE) previous.completedAt
            else maxOf(System.currentTimeMillis(), entry.created)
        } else null
        db.save(entry.copy(completedAt = timestamp))
        val title = when {
            done && previous?.status != TaskStatus.DONE -> "Tarefa concluída"
            entry.kind == EntryKind.TASK && previous == null -> "Tarefa criada"
            entry.kind == EntryKind.DOC || entry.kind == EntryKind.NOTE -> "Documentação atualizada"
            else -> null
        }
        if (title != null) LocalActivityLog.record(app, ActivityKind.PROJECT, title)
    }
    internal suspend fun linkGithubIssue(projectId: String, repo: GithubRepo, number: Int): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val added = db.linkGithubIssue(projectId, repo, number)
                if (added) {
                    publish()
                    LocalActivityLog.record(app, ActivityKind.PROJECT, "Issue vinculada a um projeto")
                }
                added
            }
        }

    suspend fun save(filter: SavedProjectFilter) = change { db.save(filter) }
    suspend fun deleteFilter(id: String) = change { db.deleteFilter(id) }

    suspend fun search(query: String, limit: Int = 30) = withContext(Dispatchers.IO) {
        mutex.withLock { db.search(query, limit) }
    }
    suspend fun exportSnapshot() = withContext(Dispatchers.IO) { mutex.withLock { db.snapshot() } }
    suspend fun restoreSnapshot(snapshot: ProjectsBackup) = change { db.restore(snapshot) }
    suspend fun updateBackup(transform: (ProjectsBackup) -> ProjectsBackup) = change { db.updateBackup(transform) }
    suspend fun deleteProject(id: String) = change { db.deleteProject(id) }
    suspend fun deleteEntry(id: String) = change { db.deleteEntry(id) }
    internal fun activityRanking(period: ProjectActivityPeriod) = revision.map {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val end = System.currentTimeMillis()
                db.activityRanking(end - period.days * 86_400_000L, end, limit = 5)
            }
        }
    }

    private suspend fun change(action: () -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock { action(); publish() }
    }

    private fun publish() {
        records.value = ProjectsSnapshot(db.projects(), db.summary())
        savedFilters.value = db.filters()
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
