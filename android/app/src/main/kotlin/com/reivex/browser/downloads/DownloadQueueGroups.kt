package com.reivex.browser.downloads

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal const val DEFAULT_DOWNLOAD_QUEUE_GROUP_ID = "default"
internal const val DOWNLOAD_QUEUE_GROUP_ID = "queueGroupId"

internal data class DownloadQueueGroup(val id: String, val name: String, val held: Boolean = false)

internal fun JSONObject.downloadQueueGroupId(): String =
    optString(DOWNLOAD_QUEUE_GROUP_ID).takeIf(String::isNotBlank) ?: DEFAULT_DOWNLOAD_QUEUE_GROUP_ID

/**
 * This setting holds new starts, not transfers already claimed by the runner.
 * Keeping the hold apart from transfer state preserves manual pauses and deadlines.
 */
internal class DownloadQueueGroups(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("download_queue_groups_v1", Context.MODE_PRIVATE)

    fun all(): List<DownloadQueueGroup> = withState { it }

    fun <T> withState(block: (List<DownloadQueueGroup>) -> T): T = synchronized(lock) {
        block(read())
    }

    fun create(
        name: String, held: Boolean = false, registeringPackage: Boolean = false,
    ): DownloadQueueGroup = withState { groups ->
        require(!registeringPackage || held)
        require(groups.size < MAX_GROUPS) { "Limite de filas atingido." }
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
        require(raw.length <= 12_000) { "As preferências de filas estão inválidas." }
        val entries = JSONArray(raw)
        require(entries.length() in 1..MAX_GROUPS) { "Quantidade de filas inválida." }
        val groups = (0 until entries.length()).map { index ->
            val item = entries.getJSONObject(index)
            val id = item.getString("id")
            val name = item.getString("name")
            require(id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID || groupId.matches(id)) { "Identificador de fila inválido." }
            require(name.length in 1..MAX_NAME_LENGTH && name.isNotBlank()) { "Nome de fila inválido." }
            DownloadQueueGroup(id, if (id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) defaultGroup.name else name,
                item.optBoolean("held"))
        }
        require(groups.map { it.id }.distinct().size == groups.size) { "Existem filas duplicadas." }
        return if (groups.any { it.id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID }) groups else listOf(defaultGroup) + groups
    }

    private fun save(groups: List<DownloadQueueGroup>) {
        val payload = JSONArray()
        groups.forEach { group ->
            payload.put(JSONObject().put("id", group.id).put("name", group.name).put("held", group.held))
        }
        check(prefs.edit().putString("groups", payload.toString()).commit()) { "Não foi possível salvar as filas." }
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
        const val MAX_GROUPS = 25
        const val MAX_NAME_LENGTH = 40
        val defaultGroup = DownloadQueueGroup(DEFAULT_DOWNLOAD_QUEUE_GROUP_ID, "Padrão")
        val groupId = Regex("[a-f0-9-]{36}")
        val lock = Any()
        val packageRegistrations = mutableSetOf<String>()
    }
}
