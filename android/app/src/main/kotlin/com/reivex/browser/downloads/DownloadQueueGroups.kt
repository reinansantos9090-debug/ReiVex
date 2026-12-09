package com.reivex.browser.downloads

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal const val DEFAULT_DOWNLOAD_QUEUE_GROUP_ID = "default"
internal const val DOWNLOAD_QUEUE_GROUP_ID = "queueGroupId"
internal const val QUEUED_SCHEDULE_SILENT = "queueScheduleSilent"
internal const val QUEUED_SCHEDULE_CONFIGURED_AT = "queueScheduleConfiguredAt"

internal const val MAX_QUEUE_BATCH_MOVE = 200
internal const val DOWNLOAD_NEW_QUEUE_PLACEMENT = "downloads.new_queue_placement"
internal const val DOWNLOAD_QUEUE_ADDED_AT = "queueAddedAt"

internal fun downloadQueuePlacementAt(created: Long, placement: String): Long =
    if (placement == "TOP") -created.coerceAtLeast(0L) else created.coerceAtLeast(0L)

internal val downloadQueuePlacementOrder = compareBy<DownloadItem> {
    it.json.optLong(DOWNLOAD_QUEUE_ADDED_AT, it.json.optLong("created"))
}.thenBy { it.json.optLong(DOWNLOAD_QUEUE_MANUAL_TIE) }
    .thenBy { it.json.optLong("created") }.thenBy { it.id }

internal const val DOWNLOAD_PREFER_NEXT = "preferNextEligible"

internal enum class DownloadQueuePriority(val rank: Int, val label: String) {
    MAXIMUM(2, "Máxima"),
    HIGH(1, "Alta"),
    STANDARD(0, "Padrão"),
    LOW(-1, "Baixa"),
    MINIMUM(-2, "Mínima");

    companion object {
        fun fromRank(rank: Int): DownloadQueuePriority = entries.firstOrNull { it.rank == rank } ?: STANDARD
    }
}


internal fun canMoveDownloadInBatch(state: String): Boolean = when (state) {
    "QUEUED", "WAITING", "PAUSED", "ERROR", "CORRUPT" -> true
    else -> false
}

internal const val MAX_QUEUE_SIMULTANEOUS = 5
internal data class DownloadQueueGroup(
    val id: String,
    val name: String,
    val held: Boolean = false,
    val parallelLimit: Int = 0,
    val highPriority: Boolean = false,
    val rateKiB: Int = 0,
    val window: DownloadQueueWindow? = null,
)

internal fun DownloadQueueGroup?.allowsQueueStart(at: Long): Boolean =
    this?.held != true && (this?.window?.allows(at) ?: true)

internal data class DownloadQueueAdmission(val id: String, val groupId: String, val activeBefore: Int)

internal fun chooseDownloadQueueAdmissions(
    jobs: List<DownloadItem>, groups: List<DownloadQueueGroup>, active: Map<String, String>,
    globalLimit: Int, now: Long,
): List<DownloadQueueAdmission> {
    val slots = (globalLimit - active.size).coerceAtLeast(0)
    if (slots == 0) return emptyList()
    val groupById = groups.associateBy { it.id }
    val closedGroups = groups.filterNot { it.allowsQueueStart(now) }.mapTo(hashSetOf()) { it.id }
    val activeGroups = active.toMutableMap()
    for (job in jobs) if (activeGroups.containsKey(job.id)) activeGroups[job.id] = job.queueGroupId
    val counts = activeGroups.values.groupingBy { it }.eachCount().toMutableMap()
    val eligible = jobs.asSequence().filter {
        it.id !in active && it.queueGroupId !in closedGroups && downloadQueueEligible(it.json, now)
    }.sortedWith(compareByDescending<DownloadItem> { it.json.optBoolean(DOWNLOAD_PREFER_NEXT) }
        .thenByDescending { groupById[it.queueGroupId]?.highPriority == true }
        .thenByDescending { DownloadQueuePriority.fromRank(it.json.optInt("priority")).rank }
        .then(downloadQueuePlacementOrder))
    return buildList {
        for (item in eligible) {
            val groupId = item.queueGroupId
            val parallel = groupById[groupId]?.parallelLimit ?: 0
            val before = counts.getOrDefault(groupId, 0)
            if (parallel > 0 && before >= parallel) continue
            add(DownloadQueueAdmission(item.id, groupId, before))
            counts[groupId] = before + 1
            if (size >= slots) break
        }
    }
}

internal fun JSONObject.downloadQueueGroupId(): String =
    optString(DOWNLOAD_QUEUE_GROUP_ID).takeIf(String::isNotBlank) ?: DEFAULT_DOWNLOAD_QUEUE_GROUP_ID

/**
 * This setting holds new starts, not transfers already claimed by the runner.
 * Keeping the hold apart from transfer state preserves manual pauses and deadlines.
 */
internal class DownloadQueueGroups(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("download_queue_groups_v1", Context.MODE_PRIVATE)

    // The runner reads group holds often. Reuse a parsed snapshot only while
    // its exact persisted JSON matches, including changes from another store.
    private var cachedRaw: String? = null
    private var cachedGroups = listOf(defaultGroup)

    fun all(): List<DownloadQueueGroup> = withState { it }

    fun <T> withState(block: (List<DownloadQueueGroup>) -> T): T = synchronized(lock) {
        block(read())
    }

    fun create(
        name: String, held: Boolean = false, registeringPackage: Boolean = false,
    ): DownloadQueueGroup = withState { groups ->
        require(!registeringPackage || held)
        require(groups.size < MAX_GROUPS) { "Limite de $MAX_GROUPS filas atingido." }
        val group = DownloadQueueGroup(UUID.randomUUID().toString(), validatedName(name, groups), held)
        save(groups + group)
        if (registeringPackage) check(packageRegistrations.add(group.id))
        group
    }

    fun rename(id: String, name: String) = withState { groups ->
        require(id != DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) { "A fila padrão não pode ser renomeada." }
        require(groups.any { it.id == id }) { "Fila não encontrada." }
        val clean = validatedName(name, groups.filterNot { it.id == id })
        save(groups.map { if (it.id == id) it.copy(name = clean) else it })
    }

    fun setHeld(id: String, held: Boolean) = withState { groups ->
        require(groups.any { it.id == id }) { "Fila não encontrada." }
        if (!held) requireNotRegistering(id)
        save(groups.map { if (it.id == id) it.copy(held = held) else it })
    }

    fun updateScheduling(id: String, parallelLimit: Int, highPriority: Boolean, rateKiB: Int) = withState { groups ->
        require(parallelLimit in 0..MAX_QUEUE_SIMULTANEOUS && rateKiB in downloadableItemRates) { "Limite de fila inválido." }
        require(groups.any { it.id == id }) { "Fila não encontrada." }
        requireNotRegistering(id)
        save(groups.map { if (it.id == id) it.copy(parallelLimit = parallelLimit, highPriority = highPriority, rateKiB = rateKiB) else it })
    }

    fun setWindow(id: String, window: DownloadQueueWindow?) = withState { groups ->
        require(groups.any { it.id == id }) { "Fila não encontrada." }
        requireNotRegistering(id)
        save(groups.map { if (it.id == id) it.copy(window = window) else it })
    }

    /** Stop this schedule without releasing any task added while it was ending. */
    fun finishWindow(id: String, expected: DownloadQueueWindow) = withState { groups ->
        if (expected.disableOnComplete && id !in packageRegistrations &&
            groups.any { it.id == id && it.window == expected }
        ) save(groups.map { if (it.id == id) it.copy(window = null, held = true) else it })
    }

    fun requireNotRegistering(id: String) = synchronized(lock) {
        check(id !in packageRegistrations) { "Aguarde o registro do pacote terminar." }
    }

    // Resolve exactly this queue. If the process dies, persisted rows remain held.
    fun finishPackageRegistration(id: String, release: Boolean) = withState { groups ->
        if (packageRegistrations.remove(id) && release) {
            require(groups.any { it.id == id && it.held }) { "Fila retida do pacote indisponível." }
            save(groups.map { if (it.id == id) it.copy(held = false) else it })
            true
        } else false
    }

    fun abandonPackageRegistration(id: String) = synchronized(lock) {
        packageRegistrations.remove(id)
        Unit
    }

    /** Serialize membership changes and runner claims with deletion. */
    fun delete(id: String, moveMembers: (DownloadQueueGroup) -> Unit) = withState { groups ->
        require(id != DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) { "A fila padrão não pode ser removida." }
        requireNotRegistering(id)
        val group = groups.firstOrNull { it.id == id } ?: error("Fila não encontrada.")
        moveMembers(group)
        save(groups.filterNot { it.id == id })
    }

    fun removeEmptyHeld(id: String, hasMembers: () -> Boolean): Unit = withState { groups ->
        if (id != DEFAULT_DOWNLOAD_QUEUE_GROUP_ID && id !in packageRegistrations && groups.any { it.id == id && it.held } && !hasMembers()) {
            save(groups.filterNot { it.id == id })
        }
    }

    private fun read(): List<DownloadQueueGroup> {
        val raw = prefs.getString("groups", null) ?: return listOf(defaultGroup)
        if (raw == cachedRaw) return cachedGroups
        require(raw.length <= MAX_SERIALIZED_CHARS) { "As preferências de filas estão inválidas." }
        val entries = JSONArray(raw)
        require(entries.length() in 1..MAX_GROUPS) { "Quantidade de filas inválida." }
        val groups = (0 until entries.length()).map { index ->
            val item = entries.getJSONObject(index)
            val id = item.getString("id")
            val name = item.getString("name")
            require(id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID || groupId.matches(id)) { "Identificador de fila inválido." }
            require(name.length in 1..MAX_NAME_LENGTH && name.isNotBlank()) { "Nome de fila inválido." }
            val window = item.optJSONObject("window")?.let { data ->
                runCatching {
                    DownloadQueueWindow(
                        data.getInt("days"), data.getInt("start"), data.getInt("end"),
                        oneShotStart = if (data.has("onceStart")) data.getLong("onceStart") else 0L,
                        oneShotEnd = if (data.has("onceEnd")) data.getLong("onceEnd") else 0L,
                        strictEnd = data.optBoolean("strictEnd"),
                        silent = data.optBoolean("silent"),
                        disableOnComplete = data.optBoolean("disableOnComplete"),
                        configuredAt = if (data.has("configuredAt")) data.getLong("configuredAt") else 0L,
                    )
                }.getOrNull()
            }
            // Old groups have no window. Invalid configurations must never start a task unrestricted.
            val held = item.optBoolean("held") || (item.has("window") && window == null)
            DownloadQueueGroup(id, if (id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) defaultGroup.name else name,
                held, item.optInt("parallelLimit").coerceIn(0, MAX_QUEUE_SIMULTANEOUS),
                item.optBoolean("highPriority"), item.optInt("rateKiB").takeIf { it in downloadableItemRates } ?: 0, window)
        }
        require(groups.map { it.id }.distinct().size == groups.size) { "Existem filas duplicadas." }
        val normalized = if (groups.any { it.id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID }) groups
            else listOf(defaultGroup) + groups
        require(normalized.size <= MAX_GROUPS) { "Quantidade de filas inválida." }
        cache(raw, normalized)
        return cachedGroups
    }

    private fun save(groups: List<DownloadQueueGroup>) {
        val payload = JSONArray()
        groups.forEach { group ->
            payload.put(JSONObject().put("id", group.id).put("name", group.name).put("held", group.held)
                .put("parallelLimit", group.parallelLimit).put("highPriority", group.highPriority).put("rateKiB", group.rateKiB)
                .apply { group.window?.let { put("window", JSONObject().put("days", it.weekdays)
                    .put("start", it.start).put("end", it.end)
                    .put("onceStart", it.oneShotStart).put("onceEnd", it.oneShotEnd)
                    .put("strictEnd", it.strictEnd).put("silent", it.silent)
                    .put("disableOnComplete", it.disableOnComplete).put("configuredAt", it.configuredAt)) } })
        }
        val raw = payload.toString()
        require(raw.length <= MAX_SERIALIZED_CHARS) { "As preferências de filas ultrapassam o limite." }
        check(prefs.edit().putString("groups", raw).commit()) { "Não foi possível salvar as filas." }
        cache(raw, groups)
    }

    private fun cache(raw: String, groups: List<DownloadQueueGroup>) {
        cachedGroups = java.util.Collections.unmodifiableList(ArrayList(groups))
        cachedRaw = raw
    }

    private fun validatedName(value: String, peers: List<DownloadQueueGroup>): String {
        val clean = value.trim()
        require(clean.length in 1..MAX_NAME_LENGTH && clean.none { it.isISOControl() }) {
            "Use um nome de fila de 1 a $MAX_NAME_LENGTH caracteres."
        }
        val key = clean.lowercase(Locale.ROOT)
        require(peers.none { it.name.lowercase(Locale.ROOT) == key }) { "Já existe uma fila com esse nome." }
        return clean
    }

    private companion object {
        const val MAX_GROUPS = 100
        const val MAX_SERIALIZED_CHARS = 48_000
        const val MAX_NAME_LENGTH = 40
        val defaultGroup = DownloadQueueGroup(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, "Padrão")
        val groupId = Regex("[a-f0-9-]{36}")
        val lock = Any()
        val packageRegistrations = mutableSetOf<String>()
    }
}
