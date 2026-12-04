package com.reivex.browser.offline

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

internal data class OfflinePage(
    val id: String,
    val title: String,
    val site: String,
    val savedAt: Long,
    val bytes: Long,
)

internal class OfflineLimitException : IOException()
internal class BrowserOfflineStore(private val root: File, workspace: String) {
    private val dir = File(root, MessageDigest.getInstance("SHA-256")
        .digest(workspace.toByteArray(Charsets.UTF_8))
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') })

    fun list(): List<OfflinePage> = synchronized(lock) { listUnlocked() }

    fun reserve(): File = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Offline directory unavailable")
        val cutoff = System.currentTimeMillis() - TEMP_MIN_AGE
        dir.listFiles()?.filter { file ->
            file.lastModified() < cutoff && (
                file.name.endsWith(".part.mhtml") || file.name.endsWith(".part.json") ||
                    (file.extension == "mhtml" && validId(file.nameWithoutExtension) &&
                        !File(dir, "${file.nameWithoutExtension}.json").exists())
                )
        }?.forEach { it.delete() }
        if (listUnlocked().size >= MAX_PER_WORKSPACE) throw OfflineLimitException()
        File(dir, UUID.randomUUID().toString().replace("-", "") + ".part.mhtml").also {
            if (!it.createNewFile()) throw IOException("Cannot reserve snapshot")
        }
    }

    fun finish(temp: File, title: String, site: String): OfflinePage = synchronized(lock) {
        val id = temp.name.removeSuffix(".part.mhtml")
        require(validId(id) && File(dir, "$id.part.mhtml").canonicalFile == temp.canonicalFile)
        val size = temp.length()
        if (size <= 0L) throw IOException("Empty web archive")
        val global = root.listFiles()?.asSequence().orEmpty()
            .filter { it.isDirectory && it.name.length == 64 }.flatMap { it.listFiles()?.asSequence().orEmpty() }
            .filter { it.isFile && it.name.endsWith(".mhtml") && !it.name.endsWith(".part.mhtml") }
            .map { it.length() }.take(MAX_GLOBAL_FILES + 1).toList()
        if (size > MAX_PAGE || global.size >= MAX_GLOBAL_FILES || global.sum() + size > MAX_GLOBAL_BYTES ||
            listUnlocked().size >= MAX_PER_WORKSPACE) throw OfflineLimitException()
        val page = OfflinePage(id, label(title, 160).ifBlank { label(site, 120).ifBlank { "Página" } },
            label(site, 120), System.currentTimeMillis(), size)
        val dest = File(dir, "$id.mhtml")
        val json = File(dir, "$id.json")
        val metaPart = File(dir, "$id.part.json")
        try {
            metaPart.writeText(JSONObject().put("title", page.title).put("site", page.site)
                .put("savedAt", page.savedAt).toString())
            if (!temp.renameTo(dest)) throw IOException("Cannot save snapshot")
            if (!metaPart.renameTo(json)) {
                dest.delete()
                throw IOException("Cannot save snapshot index")
            }
            page
        } finally {
            metaPart.delete()
        }
    }

    fun file(id: String): File? = synchronized(lock) {
        if (!validId(id) || !File(dir, "$id.json").isFile) return@synchronized null
        File(dir, "$id.mhtml").takeIf { it.isFile && it.length() in 1..MAX_PAGE }
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        if (!validId(id)) return@synchronized false
        val archive = File(dir, "$id.mhtml")
        val meta = File(dir, "$id.json")
        if (archive.exists() && !archive.delete()) return@synchronized false
        !meta.exists() || meta.delete()
    }

    /** Must be called when the corresponding browser workspace is actually deleted. */
    fun clear(): Boolean = synchronized(lock) { !dir.exists() || dir.deleteRecursively() }

    private fun listUnlocked(): List<OfflinePage> = dir.listFiles()?.asSequence().orEmpty()
        .filter { it.extension == "json" && it.length() in 1..8192 }.mapNotNull { meta ->
            val id = meta.nameWithoutExtension
            if (!validId(id)) return@mapNotNull null
            val archive = File(dir, "$id.mhtml")
            val length = archive.length()
            if (length !in 1..MAX_PAGE) return@mapNotNull null
            runCatching {
                val json = JSONObject(meta.readText())
                OfflinePage(id, label(json.optString("title"), 160), label(json.optString("site"), 120),
                    json.optLong("savedAt"), length)
            }.getOrNull()
        }.sortedByDescending(OfflinePage::savedAt).take(MAX_PER_WORKSPACE).toList()

    companion object {
        private val lock = Any()
        const val MAX_PAGE = 12L * 1024 * 1024
        private const val MAX_PER_WORKSPACE = 50
        private const val MAX_GLOBAL_FILES = 120
        private const val MAX_GLOBAL_BYTES = 200L * 1024 * 1024
        private const val TEMP_MIN_AGE = 60 * 60 * 1_000L
        private fun validId(id: String) = id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }
        private fun label(value: String, max: Int) = value.take(max).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()
    }
}

internal fun offlineSite(url: String): String? = runCatching {
    val value = java.net.URI(url)
    if (value.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || value.rawUserInfo != null) null
    else value.host?.take(120)
}.getOrNull()
