package com.reivex.browser.downloads

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal object DownloadNamingRulePreferences {
    private const val KEY = "downloads.naming_rules_v1"
    private const val MAX_JSON_LENGTH = 16_384

    suspend fun read(context: Context): List<DownloadNamingRules.Rule> =
        decode(ReiVexPreferences(context).getPreference(KEY, "[]"))

    suspend fun write(context: Context, rules: List<DownloadNamingRules.Rule>) {
        ReiVexPreferences(context).setPreference(KEY, encode(rules))
    }

    fun encode(rules: List<DownloadNamingRules.Rule>): String {
        require(rules.size <= DownloadNamingRules.LIMIT && rules.distinct().size == rules.size)
        require(rules.all { DownloadNamingRules.validated(it.host, it.extension, it.operation, it.minimumBytes, it.maximumBytes) == it })
        return JSONArray(rules.map { rule ->
            JSONObject().apply {
                rule.host?.let { put("host", it) }
                rule.extension?.let { put("extension", it) }
                rule.minimumBytes?.let { put("minimumBytes", it) }
                rule.maximumBytes?.let { put("maximumBytes", it) }
                when (val op = rule.operation) {
                    is DownloadRenameRule.Operation.Prefix -> put("op", "prefix").put("text", op.literal)
                    is DownloadRenameRule.Operation.SuffixBeforeExtension -> put("op", "suffix").put("text", op.literal)
                    is DownloadRenameRule.Operation.ReplaceLiteral ->
                        put("op", "replace").put("text", op.find).put("replacement", op.replacement)
                }
            }
        }).toString().also { require(it.length <= MAX_JSON_LENGTH) }
    }

    fun decode(encoded: String): List<DownloadNamingRules.Rule> {
        require(encoded.length <= MAX_JSON_LENGTH)
        val rows = JSONArray(encoded)
        require(rows.length() <= DownloadNamingRules.LIMIT)
        return (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            val literal = row.get("text") as? String ?: error("Invalid rule literal")
            fun optional(key: String): String? =
                if (row.has(key)) row.get(key) as? String ?: error("Invalid rule field") else null
            fun optionalBytes(key: String): Long? = if (!row.has(key)) null else when (val value = row.get(key)) {
                is Int -> value.toLong()
                is Long -> value
                else -> throw IllegalArgumentException("Expected whole bytes for a name rule")
            }
            val operation = when (row.get("op")) {
                "prefix" -> DownloadRenameRule.Operation.Prefix(literal)
                "suffix" -> DownloadRenameRule.Operation.SuffixBeforeExtension(literal)
                "replace" -> DownloadRenameRule.Operation.ReplaceLiteral(literal,
                    optional("replacement") ?: error("Missing replacement"))
                else -> error("Unknown rule operation")
            }
            requireNotNull(DownloadNamingRules.validated(optional("host"), optional("extension"), operation,
                optionalBytes("minimumBytes"), optionalBytes("maximumBytes")))
        }.also { require(it.distinct().size == it.size) }
    }
}
