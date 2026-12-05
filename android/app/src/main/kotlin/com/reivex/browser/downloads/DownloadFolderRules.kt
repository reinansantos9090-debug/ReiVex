package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object DownloadFolderRules {
    const val LIMIT = 16
    private const val KEY = "downloads.folder_rules_v1"
    private val localProviders = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents",
        "com.android.providers.media.documents")

    data class Entry(val rule: DownloadDestinationRulePolicy.Rule, val tree: String)
    data class Folder(val tree: String, val label: String)
    data class Suggestion(val tree: String, val priority: DownloadDestinationRulePolicy.Priority?) {
        fun initialHighPriorityForEnqueue(destination: String, hasWritableTree: (String) -> Boolean): Boolean {
            require(destination == tree && hasWritableTree(tree)) {
                "A pasta da regra não está mais disponível. Escolha outra pasta ou use o padrão."
            }
            return priority == DownloadDestinationRulePolicy.Priority.HIGH
        }
    }

    data class Snapshot(val entries: List<Entry>, val writeGrants: Set<String>) {
        fun suggest(url: String, name: String, exactSize: Long?, manualDestination: Boolean = false): Suggestion? {
            if (manualDestination || entries.isEmpty()) return null
            val host = runCatching {
                URI(url).takeIf { it.userInfo == null && (it.scheme.equals("http", true) || it.scheme.equals("https", true)) }?.host
            }.getOrNull()
            val selection = DownloadDestinationRulePolicy.select(
                DownloadDestinationRulePolicy.Input(host, name, exactSize),
                entries.map { entry -> entry.rule.copy(
                    destination = entry.rule.destination.copy(writableGrantVerified = entry.tree in writeGrants),
                ) },
                DownloadDestinationRulePolicy.Destination("default", DownloadDestinationRulePolicy.DestinationKind.APP_DEFAULT),
            )
            if (selection.source != DownloadDestinationRulePolicy.Source.RULE) return null
            return entries.firstOrNull { it.rule.id == selection.matchedRuleId }
                ?.let { Suggestion(it.tree, selection.priority) }
        }
    }

    fun entry(
        id: String, host: String?, extension: String?, min: Long?, max: Long?, tree: String,
        priority: DownloadDestinationRulePolicy.Priority? = null,
    ): Entry? {
        if (!localTree(tree)) return null
        val rule = DownloadDestinationRulePolicy.Rule(id, host, extension, min, max,
            DownloadDestinationRulePolicy.Destination(id, DownloadDestinationRulePolicy.DestinationKind.SAF_TREE), priority)
        return Entry(rule, tree).takeIf { DownloadDestinationRulePolicy.validRule(rule) }
    }

    /** Off the UI thread, immediately before enqueueing a new task. */
    fun initialHighPriorityForEnqueue(context: Context, destination: String, suggestion: Suggestion?): Boolean =
        suggestion?.initialHighPriorityForEnqueue(destination) { tree ->
            runCatching {
                selectedDownloadTree(context, tree)?.let { DocumentFile.fromTreeUri(context, it) }
                    ?.let { it.isDirectory && it.canWrite() } == true
            }.getOrDefault(false)
        } ?: false

    suspend fun read(context: Context): Snapshot = withContext(Dispatchers.IO) {
        val entries = decode(ReiVexPreferences(context).getPreference(KEY, "[]"))
        Snapshot(entries, grants(context))
    }

    suspend fun write(context: Context, entries: List<Entry>) {
        require(entries.size <= LIMIT && entries.map { it.rule.id }.distinct().size == entries.size)
        require(entries.all { localTree(it.tree) && DownloadDestinationRulePolicy.validRule(it.rule) })
        ReiVexPreferences(context).setPreference(KEY, encode(entries))
    }

    suspend fun folders(context: Context): List<Folder> = withContext(Dispatchers.IO) {
        grants(context).sorted().take(32).mapIndexed { index, tree ->
            Folder(tree, downloadTreeName(context, tree)?.take(80) ?: "Pasta autorizada ${index + 1}")
        }
    }

    internal fun encode(entries: List<Entry>): String = JSONArray(entries.map { entry ->
        JSONObject().put("id", entry.rule.id).put("tree", entry.tree).apply {
            entry.rule.exactHost?.let { put("host", it) }
            entry.rule.extension?.let { put("extension", it) }
            entry.rule.minimumBytes?.let { put("min", it) }
            entry.rule.maximumBytes?.let { put("max", it) }
            when (entry.rule.priority) {
                DownloadDestinationRulePolicy.Priority.HIGH -> put("priority", "high")
                DownloadDestinationRulePolicy.Priority.NORMAL -> put("priority", "normal")
                null -> Unit
            }
        }
    }).toString()

    internal fun decode(value: String): List<Entry> = runCatching {
        require(value.length <= 40_000)
        val array = JSONArray(value)
        require(array.length() <= LIMIT)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val host = item.opt("host")
            val extension = item.opt("extension")
            val min = item.opt("min")
            val max = item.opt("max")
            if ((item.has("host") && host !is String) || (item.has("extension") && extension !is String) ||
                (item.has("min") && min !is Int && min !is Long) || (item.has("max") && max !is Int && max !is Long)
            ) return@mapNotNull null
            entry(item.opt("id") as? String ?: return@mapNotNull null, host as? String, extension as? String,
                (min as? Number)?.toLong(), (max as? Number)?.toLong(),
                item.opt("tree") as? String ?: return@mapNotNull null,
                when (item.opt("priority")) {
                    "high" -> DownloadDestinationRulePolicy.Priority.HIGH
                    "normal" -> DownloadDestinationRulePolicy.Priority.NORMAL
                    else -> null
                },
            )
        }.distinctBy { it.rule.id }
    }.getOrDefault(emptyList())

    private fun grants(context: Context): Set<String> = runCatching {
        context.contentResolver.persistedUriPermissions.asSequence().filter { it.isReadPermission && it.isWritePermission }
            .map { it.uri.toString() }.filter(::localTree).toSet()
    }.getOrDefault(emptySet())

    private fun localTree(tree: String): Boolean = tree.length in 1..2_048 && runCatching {
        val uri = Uri.parse(tree)
        uri.scheme == "content" && uri.authority in localProviders && uri.query == null && uri.fragment == null &&
            DocumentsContract.isTreeUri(uri)
    }.getOrDefault(false)
}
