package com.reivex.browser.github

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal object GithubWriteFields {
    private val slug = Regex("[A-Za-z0-9-]{1,100}")
    private val listFields = setOf("labels", "reviewers", "team_reviewers")

    fun inputs(raw: String): JSONObject? = runCatching {
        val parser = JSONTokener(raw)
        val result = parser.nextValue() as JSONObject
        check(parser.nextClean() == '\u0000' && result.length() <= 10)
        check(result.keys().asSequence().all { key ->
            key.matches(Regex("[A-Za-z0-9_-]{1,100}")) &&
                (result.opt(key) is Boolean || result.opt(key) is Number || result.opt(key) is String)
        })
        result
    }.getOrNull()

    fun payload(base: JSONObject, fields: List<Pair<String, Boolean>>, entered: Map<String, String>): JSONObject? {
        val result = JSONObject(base.toString())
        for ((key, optional) in fields) {
            val value = entered[key].orEmpty().trim()
            if (value.isEmpty()) {
                if (optional) continue
                return null
            }
            when (key) {
                in listFields -> {
                    val values = value.split(',').map(String::trim).distinct()
                    if (values.size !in 1..20 || values.any(String::isBlank)) return null
                    if (key != "labels" && values.any { !slug.matches(it) }) return null
                    result.put(key, JSONArray(values))
                }
                "inputs" -> result.put(key, inputs(value) ?: return null)
                "head", "base", "ref" -> {
                    if (value.any { it.isWhitespace() || it.isISOControl() } || ".." in value) return null
                    result.put(key, value)
                }
                else -> result.put(key, value)
            }
        }
        if (fields.any { it.first == "reviewers" } && !result.has("reviewers") && !result.has("team_reviewers")) return null
        if (result.has("head") && result.optString("head") == result.optString("base")) return null
        return result
    }

    /**
     * A deliberately conservative preflight for ordinary top-level workflow triggers.
     * Unrecognized YAML is never dispatched in-app; GitHub also validates the request.
     */
    fun isManualWorkflow(yaml: String): Boolean {
        val top = Regex("""^(?:on|"on"|'on')\s*:\s*(.*?)\s*(?:#.*)?$""")
        val event = Regex("""^(?:workflow_dispatch|"workflow_dispatch"|'workflow_dispatch')\s*:\s*.*$""")
        // Limit accepted forms to an exact scalar, simple inline lists, and direct mapping keys.
        val onLine = yaml.lineSequence().map { it.trimEnd() }.toList()
        val index = onLine.indexOfFirst { top.matches(it) }
        if (index == -1) return false
        val inline = top.matchEntire(onLine[index])?.groupValues?.get(1).orEmpty()
        if (inline.isNotEmpty()) {
            return if (inline.startsWith('[') && inline.endsWith(']')) {
                inline.substring(1, inline.length - 1).split(',').any { it.trim().trim('\'', '"') == "workflow_dispatch" }
            } else inline.trim('\'', '"') == "workflow_dispatch"
        }
        val children = onLine.drop(index + 1)
            .filterNot { it.isBlank() || it.trimStart().startsWith('#') }
            .takeWhile { it.startsWith(' ') }
        val indent = children.firstOrNull()?.indexOfFirst { it != ' ' } ?: return false
        return children.any {
            it.indexOfFirst { c -> c != ' ' } == indent &&
                (event.matches(it.trimStart()) ||
                    it.trimStart().removeSuffix(" #").matches(Regex("""-\s*workflow_dispatch\s*(?:#.*)?""")))
        }
    }
}
