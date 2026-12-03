package com.reivex.browser.activity.monitoring

import android.content.Context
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
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class MonitoredRepository(
    val slug: String,
    val generation: String = UUID.randomUUID().toString(),
    val repositoryId: Long = 0L,
    val defaultBranch: String = "",
    val baselines: Map<PublicActivityKind, List<String>> = emptyMap(),
    val checkedAt: Long = 0L,
    val status: String = "",
)

internal class PublicActivityMonitor private constructor(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("reivex_public_activity_monitor_v1", Context.MODE_PRIVATE)
    private val activityRepository = ActivityRepository.get(this.context)
    private val api = PublicActivityClient()
    private val mutex = Mutex()
    private val checkMutex = Mutex()
    private val state = MutableStateFlow<List<MonitoredRepository>>(emptyList())
    val repositories = state.asStateFlow()
    private var loaded = false

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    suspend fun enable(raw: String) = withContext(Dispatchers.IO) {
        val slug = requireNotNull(normalizedPublicRepo(raw)) { "Use o formato dono/repositório." }
        require(ActivityKind.GITHUB in activityRepository.enabledKinds.value) { "Habilite o registro de GitHub primeiro." }
        val identity = try { api.identify(slug) } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw IllegalArgumentException("Não foi possível confirmar que esse repositório está público.")
        }
        mutex.withLock {
            loadLocked()
            require(ActivityKind.GITHUB in activityRepository.enabledKinds.value) { "Habilite o registro de GitHub primeiro." }
            require(state.value.none { it.slug == slug }) { "Este repositório já está sendo acompanhado." }
            require(state.value.size < MAX_REPOSITORIES) { "Limite de $MAX_REPOSITORIES repositórios atingido." }
            // Enqueue first so a successful preference write never leaves a source without scheduled work.
            val work = PeriodicWorkRequestBuilder<PublicGithubActivityWorker>(12, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, work)
            saveLocked(state.value + MonitoredRepository(slug, repositoryId = identity.repositoryId, defaultBranch = identity.defaultBranch))
        }
    }

    suspend fun disable(slug: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            saveLocked(state.value.filterNot { it.slug == slug })
            if (state.value.isEmpty()) WorkManager.getInstance(context).cancelUniqueWork(WORK)
        }
    }

    suspend fun discardBaselines() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            if (state.value.isNotEmpty()) saveLocked(state.value.map {
                it.copy(generation = UUID.randomUUID().toString(), baselines = emptyMap(), checkedAt = 0L, status = "")
            })
        }
    }

    suspend fun checkAll() {
        if (ActivityKind.GITHUB !in activityRepository.enabledKinds.value) return
        load()
        checkMutex.withLock { state.value.forEach { check(it) } }
    }

    suspend fun checkSelected(slug: String) {
        if (ActivityKind.GITHUB !in activityRepository.enabledKinds.value) return
        load()
        checkMutex.withLock {
            state.value.firstOrNull { it.slug == slug }?.let {
                require(it.checkedAt == 0L || System.currentTimeMillis() - it.checkedAt >= 120_000L) {
                    "Aguarde dois minutos entre consultas do mesmo repositório."
                }
                check(it)
            }
        }
    }

    private suspend fun shouldContinue(source: MonitoredRepository) = mutex.withLock {
        ActivityKind.GITHUB in activityRepository.enabledKinds.value && state.value.any { it.generation == source.generation }
    }

    private suspend fun check(source: MonitoredRepository) {
        if (!shouldContinue(source)) return
        val startedAt = System.currentTimeMillis()
        val remote = try {
            api.identify(source.slug)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            finish(source, null, emptyMap(), "Não foi possível confirmar a origem pública.", startedAt)
            return
        }
        if (source.repositoryId != remote.repositoryId) {
            finish(source, null, emptyMap(), "A origem mudou. Pare e habilite o acompanhamento novamente.", startedAt)
            return
        }
        val sampled = linkedMapOf<PublicActivityKind, List<String>>()
        for (kind in PublicActivityKind.entries) {
            if (!shouldContinue(source)) return
            try {
                sampled[kind] = api.sample(source.slug, remote, kind)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Some public repositories do not expose Actions or other slices.
                // A failed slice is not an empty snapshot and never clears an existing anchor.
            }
        }
        val label = when (sampled.size) {
            0 -> "Histórico indisponível."
            PublicActivityKind.entries.size -> ""
            else -> "Histórico parcial: alguns dados não ficaram disponíveis."
        }
        finish(source, remote, sampled, label, startedAt)
    }

    private suspend fun finish(
        source: MonitoredRepository, remote: PublicRepositorySnapshot?, sampled: Map<PublicActivityKind, List<String>>,
        status: String, startedAt: Long,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (ActivityKind.GITHUB !in activityRepository.enabledKinds.value) return@withLock
            val current = state.value.firstOrNull { it.generation == source.generation } ?: return@withLock
            if (current.checkedAt >= startedAt) return@withLock
            val baselines = current.baselines.toMutableMap()
            if (remote != null && current.defaultBranch != remote.defaultBranch) baselines.remove(PublicActivityKind.COMMITS)
            sampled.forEach { (kind, ids) ->
                ActivitySlice(ids, baselines[kind]).newIds().asReversed().forEach { id ->
                    activityRepository.record(ActivityEvent(
                        key = "github-public-monitor:${current.repositoryId}:${kind.name}:$id",
                        kind = ActivityKind.GITHUB, title = kind.title, detail = current.slug,
                    ))
                }
                baselines[kind] = ids
            }
            val next = current.copy(defaultBranch = remote?.defaultBranch ?: current.defaultBranch,
                baselines = baselines, checkedAt = startedAt, status = status)
            saveLocked(state.value.map { if (it.generation == next.generation) next else it })
        }
    }

    private fun loadLocked() {
        if (loaded) return
        val blob = JSONArray(prefs.getString("sources", "[]") ?: "[]")
        state.value = (0 until minOf(blob.length(), MAX_REPOSITORIES)).mapNotNull { n ->
            val obj = blob.optJSONObject(n) ?: return@mapNotNull null
            val slug = normalizedPublicRepo(obj.optString("slug")) ?: return@mapNotNull null
            val stamps = obj.optJSONObject("baselines")
            val baselines = PublicActivityKind.entries.mapNotNull { kind ->
                val ids = stamps?.optJSONArray(kind.name) ?: return@mapNotNull null
                kind to (0 until minOf(ids.length(), 15)).map { ids.optString(it) }
            }.toMap()
            MonitoredRepository(slug, obj.getString("generation"), obj.optLong("repositoryId"), obj.optString("branch"),
                baselines, obj.optLong("checkedAt"), obj.optString("status"))
        }
        loaded = true
    }

    private fun saveLocked(next: List<MonitoredRepository>) {
        val data = JSONArray(next.map { source ->
            JSONObject().put("slug", source.slug).put("generation", source.generation)
                .put("repositoryId", source.repositoryId).put("branch", source.defaultBranch)
                .put("checkedAt", source.checkedAt).put("status", source.status)
                .put("baselines", JSONObject(source.baselines.mapKeys { it.key.name }.mapValues { JSONArray(it.value) }))
        })
        check(prefs.edit().putString("sources", data.toString()).commit())
        state.value = next
    }

    companion object {
        const val MAX_REPOSITORIES = 4
        private const val WORK = "reivex-public-github-activity"
        @Volatile private var instance: PublicActivityMonitor? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: PublicActivityMonitor(context).also { instance = it }
        }
    }
}

class PublicGithubActivityWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        PublicActivityMonitor.get(applicationContext).checkAll()
        Result.success()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Wait for the next low-frequency run rather than amplifying API failures with retries.
        Result.failure()
    }
}
