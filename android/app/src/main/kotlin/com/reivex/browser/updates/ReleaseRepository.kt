package com.reivex.browser.updates

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.reivex.browser.activity.ActivityEvent
import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.ActivityRepository
import com.reivex.browser.projects.ProjectsStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ReleaseRepository private constructor(private val context: Context) {
    private val preferences by lazy { context.getSharedPreferences("reivex_release_sources", Context.MODE_PRIVATE) }
    private val client = GitHubReleaseClient()
    private val lock = Mutex()
    private val syncLock = Mutex()
    private var loaded = false
    private val statuses = MutableStateFlow<List<ReleaseStatus>>(emptyList())
    val state: StateFlow<List<ReleaseStatus>> = statuses.asStateFlow()
    private val projects by lazy { ProjectsStore.get(context) }
    val resolvedState: StateFlow<List<ReleaseStatus>> by lazy {
        combine(state, projects.loadedProjects, projects.loadFailed) { saved, local, failed ->
            val byId = local?.associateBy { it.id }
            saved.map { it.withLocalProject(it.source.projectId?.let { id -> byId?.get(id) }, local != null, failed) }
        }.stateIn(CoroutineScope(SupervisorJob() + Dispatchers.IO), SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    private suspend fun resolve(status: ReleaseStatus): ReleaseStatus {
        val id = status.source.projectId ?: return status
        return try {
            status.withLocalProject(projects.project(id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: android.database.SQLException) {
            status.withLocalProject(null, projectsFailed = true)
        }
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock { loadLocked() }
    }

    private fun loadLocked() {
        if (loaded) return
        val data = JSONArray(preferences.getString("sources_v1", "[]") ?: "[]")
        statuses.value = (0 until data.length()).mapNotNull { index ->
            data.optJSONObject(index)?.let(::decodeStatus)
        }
        loaded = true
    }

    suspend fun saveSource(
        project: String, repository: String, knownTag: String, includePrerelease: Boolean, id: String? = null,
        projectId: String? = null,
    ): ReleaseSource = withContext(Dispatchers.IO) {
        val slug = repository.trim()
        val linkedProject = projectId?.let { requireNotNull(projects.project(it)) { "Este projeto local não está disponível." } }
        val fallbackName = linkedProject?.name?.take(100) ?: project
        require(fallbackName.isNotBlank() && fallbackName.length <= 100) { "Informe um nome de projeto (até 100 caracteres)." }
        require(ReleaseSource.validRepo(slug)) { "Informe um repositório no formato dono/repositório." }
        require(knownTag.length <= 200) { "A versão conhecida precisa ter até 200 caracteres." }
        val source = ReleaseSource(id ?: UUID.randomUUID().toString(), fallbackName.trim(), slug,
            knownTag.trim(), includePrerelease, projectId)
        lock.withLock srcLock@{
            loadLocked()
            val previous = statuses.value.firstOrNull { it.source.id == source.id }
            require(previous != null || statuses.value.size < 20) { "Limite de 20 origens atingido." }
            val replacement = if (previous != null && previous.source.repository.equals(slug, ignoreCase = true)) {
                previous.copy(source = source, releases = previous.releases.filter { includePrerelease || !it.prerelease })
            } else ReleaseStatus(source)
            val list = statuses.value
            persistLocked(if (previous == null) list + replacement else list.map { if (it.source.id == source.id) replacement else it })
            schedule()
        }
        source
    }

    suspend fun removeSource(id: String) = withContext(Dispatchers.IO) {
        lock.withLock srcLock@{
            loadLocked()
            val status = statuses.value.firstOrNull { it.source.id == id } ?: return@srcLock
            persistLocked(statuses.value.filterNot { it.source.id == id })
            if (statuses.value.isEmpty()) WorkManager.getInstance(context).cancelUniqueWork(WORK)
            activity("removed:$id", "Origem de atualizações removida", resolve(status).source.project)
        }
    }

    suspend fun markOpened(sourceId: String, releaseId: Long) = mark(sourceId, releaseId, confirmed = false)
    suspend fun confirmInstalled(sourceId: String, releaseId: Long) = mark(sourceId, releaseId, confirmed = true)

    private suspend fun mark(sourceId: String, releaseId: Long, confirmed: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock srcLock@{
            loadLocked()
            val status = statuses.value.firstOrNull { it.source.id == sourceId } ?: return@srcLock
            val release = status.releases.firstOrNull { it.id == releaseId } ?: return@srcLock
            val source = if (confirmed && status.source.projectId == null) status.source.copy(knownTag = release.tag) else status.source
            val replacement = status.copy(
                source = source,
                releases = status.releases.map {
                    if (it.id != releaseId) it else if (confirmed) it.copy(installationConfirmed = true)
                    else it.copy(opened = true)
                },
            )
            replaceLocked(replacement)
            val kind = if (confirmed) "confirmed" else "opened"
            val title = if (confirmed) "Instalação confirmada por você" else "Release aberta no GitHub"
            activity("$kind:$sourceId:$releaseId", title, "${resolve(replacement).source.project}: ${release.tag}")
        }
    }

    /** Returns whether WorkManager should retry. Successful caches stay visible offline. */
    internal suspend fun syncAll(): Boolean {
        load()
        val ids = state.value.map { it.source.id }
        var retry = false
        for (id in ids) if (sync(id)) retry = true
        return retry
    }

    internal suspend fun sync(id: String): Boolean = withContext(Dispatchers.IO) {
        syncLock.withLock {
            load()
            val original = state.value.firstOrNull { it.source.id == id } ?: return@withLock false
            val result = try {
                client.list(original.source)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failure = GitHubReleaseClient.failure(error)
                lock.withLock srcLock@{
                    val status = statuses.value.firstOrNull { it.source == original.source } ?: return@srcLock
                    val streak = (status.consecutiveFailures + 1).coerceAtMost(100)
                    replaceLocked(status.copy(lastAttempt = System.currentTimeMillis(), error = failure.messageForUser,
                        consecutiveFailures = streak))
                    if (streak == 3) activity("error:$id:${status.lastSuccess}", "Falha repetida ao buscar releases",
                        "${resolve(status).source.project}: ${failure.messageForUser}")
                }
                return@withLock failure.retryable
            }
            lock.withLock srcLock@{
                val status = statuses.value.firstOrNull { it.source == original.source } ?: return@srcLock
                val old = status.releases.associateBy { it.id }
                val releases = result.map { incoming ->
                    old[incoming.id]?.let {
                        incoming.copy(opened = it.opened, installationConfirmed = it.installationConfirmed)
                    } ?: incoming
                }
                val now = System.currentTimeMillis()
                replaceLocked(status.copy(releases = releases, lastAttempt = now, lastSuccess = now,
                    error = null, consecutiveFailures = 0))
                // Don't turn a first sync of release history into a burst of activities.
                val effectiveSource = resolve(status).source
                releases.firstOrNull {
                    it.id !in old && compareReleaseTag(it.tag, effectiveSource.knownTag) == TagRelation.NEWER
                }?.let { release ->
                    if (activity("detected:$id:${release.id}", "Atualização detectada",
                            "${effectiveSource.project}: ${release.tag}")) {
                        ReleaseNotifications.show(context, effectiveSource, release)
                    }
                }
            }
            false
        }
    }

    private fun schedule() {
        val work = PeriodicWorkRequestBuilder<ReleaseCheckWorker>(12, TimeUnit.HOURS)
            .setInitialDelay(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    private suspend fun activity(key: String, title: String, detail: String) =
        ActivityRepository.get(context).record(ActivityEvent("release:$key", ActivityKind.UPDATE, title, detail))

    private fun replaceLocked(status: ReleaseStatus) =
        persistLocked(statuses.value.map { if (it.source.id == status.source.id) status else it })

    private fun persistLocked(data: List<ReleaseStatus>) {
        val encoded = JSONArray(data.map(::encodeStatus)).toString()
        check(preferences.edit().putString("sources_v1", encoded).commit()) { "Não foi possível salvar as origens." }
        statuses.value = data
    }

    companion object {
        private const val WORK = "reivex-project-releases-periodic"
        @Volatile private var instance: ReleaseRepository? = null
        fun get(context: Context): ReleaseRepository = instance ?: synchronized(this) {
            instance ?: ReleaseRepository(context.applicationContext).also { instance = it }
        }
    }
}

class ReleaseCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        if (ReleaseRepository.get(applicationContext).syncAll() && runAttemptCount < 3) Result.retry()
        else Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.failure()
    }
}

internal fun encodeStatus(s: ReleaseStatus): JSONObject = JSONObject().apply {
    val source = s.source
    put("id", source.id); put("project", source.project); put("repository", source.repository)
    put("knownTag", source.knownTag); put("includePrerelease", source.includePrerelease)
    source.projectId?.let { put("projectId", it) }
    put("lastAttempt", s.lastAttempt); put("lastSuccess", s.lastSuccess)
    if (s.error != null) put("error", s.error)
    put("consecutiveFailures", s.consecutiveFailures)
    put("releases", JSONArray(s.releases.map { r ->
        JSONObject().apply {
            put("id", r.id); put("tag_name", r.tag); put("name", r.title); put("body", r.notes)
            put("published_at", r.publishedAt); put("prerelease", r.prerelease)
            put("opened", r.opened); put("installationConfirmed", r.installationConfirmed)
            put("assets", JSONArray(r.assets.map { a -> JSONObject().put("name", a.name).put("size", a.size) }))
        }
    }))
}

internal fun decodeStatus(json: JSONObject): ReleaseStatus? {
    val slug = json.optString("repository")
    val id = json.optString("id")
    val title = json.optString("project")
    if (!ReleaseSource.validRepo(slug) || id.isBlank() || title.isBlank()) return null
    val projectId = (json.opt("projectId") as? String)?.takeIf { it.isNotBlank() }
    val src = ReleaseSource(id, title, slug, json.optString("knownTag"), json.optBoolean("includePrerelease"), projectId)
    val releases = json.optJSONArray("releases") ?: JSONArray()
    return ReleaseStatus(src, (0 until releases.length()).mapNotNull {
        releases.optJSONObject(it)?.let { GitHubReleaseClient.decodeRelease(it, fromCache = true) }
    }, json.optLong("lastAttempt"), json.optLong("lastSuccess"),
        json.optString("error").ifBlank { null }, json.optInt("consecutiveFailures"))
}
