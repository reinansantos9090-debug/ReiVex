package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class DownloadCustomCategoryIcon(val label: String) {
    FOLDER("Pasta"), DOCUMENT("Documento"), VIDEO("Vídeo"), MUSIC("Música"), IMAGE("Imagem"), STAR("Estrela"),
}

internal data class DownloadCustomCategory(
    val id: String,
    val title: String,
    val icon: DownloadCustomCategoryIcon,
    val extensions: List<String>,
    val destination: String? = null,
)

internal object DownloadCustomCategoryPolicy {
    const val LIMIT = 16
    const val MAX_TITLE = 32
    const val MAX_EXTENSIONS = 16
    private val ids = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    private val extension = Regex("[a-z0-9]{1,16}")
    private val localAuthorities = setOf(
        "com.android.externalstorage.documents", "com.android.providers.downloads.documents",
        "com.android.providers.media.documents",
    )

    fun parseExtensions(text: String): List<String>? {
        if (text.length > 512) return null
        val values = text.split(Regex("[,;\\s]+")).filter(String::isNotBlank)
            .map { it.removePrefix(".").lowercase(Locale.ROOT) }.distinct()
        return values.takeIf { it.size in 1..MAX_EXTENSIONS && it.all(extension::matches) }
    }

    fun titleKey(title: String): String = java.text.Normalizer.normalize(title.trim(), java.text.Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)

    fun validationError(entries: List<DownloadCustomCategory>): String? {
        val normalized = entries.map { titleKey(it.title) }
        val builtIns = DownloadCategory.entries.map { titleKey(it.label) }.toSet()
        if (entries.size > LIMIT) return "São permitidas até $LIMIT categorias personalizadas."
        if (entries.map { it.id }.distinct().size != entries.size || entries.any { !ids.matches(it.id) })
            return "A identificação da categoria não é válida."
        if (entries.any { entry -> entry.title.isBlank() || entry.title != entry.title.trim() || entry.title.length > MAX_TITLE ||
                entry.title.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } })
            return "Use um nome visível de até $MAX_TITLE caracteres."
        if (normalized.distinct().size != normalized.size || normalized.any { it in builtIns })
            return "Use um nome diferente das outras categorias."
        val extensions = entries.flatMap { it.extensions }
        if (entries.any { it.extensions.size !in 1..MAX_EXTENSIONS } || extensions.any { !extension.matches(it) })
            return "Informe até $MAX_EXTENSIONS extensões simples, como pdf, epub ou 7z."
        if (extensions.distinct().size != extensions.size) return "Cada extensão pode pertencer a apenas uma categoria personalizada."
        if (entries.any { it.destination != null && !safeTreeText(it.destination) }) return "A pasta indicada não é compatível."
        return null
    }

    fun safeTreeText(value: String): Boolean {
        if (value.length !in 1..2_048 || value.any(Char::isISOControl)) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme == "content" && uri.authority in localAuthorities && uri.rawQuery == null &&
            uri.rawFragment == null && uri.rawPath?.substringBeforeLast('/') == "/tree" &&
            !uri.rawPath.orEmpty().substringAfterLast('/').isBlank()
    }

    fun match(entries: List<DownloadCustomCategory>, filename: String): DownloadCustomCategory? {
        val suffix = DownloadFileKind.extension(filename.trim())
        return entries.firstOrNull { suffix in it.extensions }
    }
}

internal data class DownloadCustomCategorySnapshot(
    val entries: List<DownloadCustomCategory>,
    val writableDestinations: Set<String>,
)

internal fun suggestedCustomCategoryDestination(
    explicitDestination: Boolean,
    existingDownload: Boolean,
    folderRule: String?,
    category: DownloadCustomCategory?,
    writableDestinations: Set<String>,
): String? {
    if (explicitDestination || existingDownload) return null
    return folderRule ?: category?.destination?.takeIf { it in writableDestinations }
}

internal class DownloadCustomCategoryStore(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("download_custom_categories", Context.MODE_PRIVATE)

    /** A corrupt store is unavailable, not an empty category list overwrite. */
    fun read(): List<DownloadCustomCategory>? {
        return try {
        val stored = preferences.getString(KEY, "[]") ?: return null
        if (stored.length > 42_000) return null
        val array = JSONArray(stored)
        if (array.length() > DownloadCustomCategoryPolicy.LIMIT) return null
        val entries = List(array.length()) { index ->
            val item = array.getJSONObject(index)
            val icon = DownloadCustomCategoryIcon.valueOf(item.getString("icon"))
            val exts = item.getJSONArray("exts")
            if (exts.length() !in 1..DownloadCustomCategoryPolicy.MAX_EXTENSIONS) return null
            DownloadCustomCategory(
                item.getString("id"), item.getString("title"), icon,
                List(exts.length()) { exts.get(it) as? String ?: return null },
                if (item.has("destination")) item.get("destination") as? String ?: return null else null,
            )
        }
        entries.takeIf { DownloadCustomCategoryPolicy.validationError(it) == null }
        } catch (_: Exception) { null }
    }

    fun writableDestinations(entries: List<DownloadCustomCategory>): Set<String> {
        val registered = runCatching {
            app.contentResolver.persistedUriPermissions.map { Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission) }
        }.getOrDefault(emptyList())
        return entries.mapNotNull { it.destination }.filterTo(mutableSetOf()) { destination ->
            DownloadCustomCategoryPolicy.safeTreeText(destination) &&
                runCatching { DocumentsContract.isTreeUri(Uri.parse(destination)) }.getOrDefault(false) &&
                hasDownloadTreeGrant(destination, registered)
        }
    }

    suspend fun snapshot(): DownloadCustomCategorySnapshot = withContext(Dispatchers.IO) {
        val entries = checkNotNull(read()) { "Não foi possível ler as categorias personalizadas." }
        DownloadCustomCategorySnapshot(entries, writableDestinations(entries))
    }

    suspend fun write(previous: List<DownloadCustomCategory>, entries: List<DownloadCustomCategory>) =
        withContext(Dispatchers.IO) {
            val error = DownloadCustomCategoryPolicy.validationError(entries)
            require(error == null) { error.orEmpty() }
            val previousFolders = previous.associate { it.id to it.destination }
            val writable = writableDestinations(entries)
            require(entries.all { it.destination == null || it.destination == previousFolders[it.id] ||
                it.destination in writable }) { "Autorize a pasta no seletor do Android antes de salvar." }
            synchronized(storageLock) {
                check(previous == read()) { "As categorias mudaram. Atualize a lista e tente novamente." }
                val encoded = JSONArray(entries.map { entry -> JSONObject().put("id", entry.id)
                    .put("title", entry.title).put("icon", entry.icon.name).put("exts", JSONArray(entry.extensions))
                    .apply { entry.destination?.let { put("destination", it) } } }).toString()
                check(preferences.edit().putString(KEY, encoded).commit()) { "Não foi possível salvar a categoria." }
            }
        }

    private companion object {
        const val KEY = "categories_v1"
        val storageLock = Any()
    }
}
