package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import java.net.URI

/** Imports only host names, never page scripts or credentials; list replaces the previous import. */
internal object BrowserCustomHosts {
    private val host = Regex("(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    @Volatile private var domains: Set<String>? = null
    private fun normalize(raw: String) = raw.lowercase(java.util.Locale.ROOT).trimEnd('.')
    fun parse(text: String): Set<String> = buildSet {
        text.lineSequence().forEach { row ->
            // A comment begins a token. Never strip # inside an Adblock
            // cosmetic rule, which would turn it into a broad host block.
            val fields = row.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                .takeWhile { !it.startsWith('#') }
            val candidates = when {
                fields.firstOrNull() in setOf("0.0.0.0", "127.0.0.1", "::", "::1") -> fields.drop(1)
                fields.size == 1 -> {
                    val field = fields.first()
                    listOf(if (field.startsWith("||") && field.endsWith("^"))
                        field.removePrefix("||").removeSuffix("^") else field)
                }
                else -> emptyList()
            }
            candidates.forEach { raw ->
                val name = normalize(raw)
                if (name.matches(host) && name.any(Char::isLetter) && !name.endsWith(".localhost") && size < 40_000)
                    add(name)
            }
        }
    }
    @Synchronized fun load(context: Context): Int {
        val current = domains ?: DownloadAdvancedPreferences(context).store.getStringSet("custom_hosts", emptySet()).orEmpty()
            .toSet().also { domains = it }
        return current.size
    }
    @Synchronized fun replace(context: Context, file: Uri): Int {
        val bytes = context.contentResolver.openInputStream(file)?.use { source ->
            val buffer = ByteArray(8192)
            val result = java.io.ByteArrayOutputStream()
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                require(result.size() + n <= 2_000_000) { "Lista maior que 2 MB." }
                result.write(buffer, 0, n)
            }
            result.toByteArray()
        } ?: error("Não foi possível ler o arquivo.")
        val next = parse(bytes.toString(Charsets.UTF_8).trimStart('\uFEFF'))
        require(next.isNotEmpty()) { "Nenhum domínio compatível." }
        check(DownloadAdvancedPreferences(context).store.edit().putStringSet("custom_hosts", next).commit())
        domains = next
        return next.size
    }
    @Synchronized fun clear(context: Context) {
        check(DownloadAdvancedPreferences(context).store.edit().remove("custom_hosts").commit())
        domains = emptySet()
    }
    fun blocked(url: String): Boolean {
        val imported = domains ?: return false
        if (imported.isEmpty()) return false
        var name = normalize(runCatching { URI(url).host }.getOrNull() ?: return false)
        while ('.' in name) {
            if (name in imported) return true
            name = name.substringAfter('.')
        }
        return false
    }
}
