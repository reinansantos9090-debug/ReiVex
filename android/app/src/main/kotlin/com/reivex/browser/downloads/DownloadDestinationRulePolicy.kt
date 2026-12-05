package com.reivex.browser.downloads

import java.net.IDN
import java.util.Locale

/** Pure matcher for explicit destination rules. No URI grants, paths, or files are accessed here. */
internal object DownloadDestinationRulePolicy {
    const val MAX_RULES = 100
    const val MAX_ID_CHARS = 128
    const val MAX_DESTINATION_KEY_CHARS = 2_048

    enum class Priority { NORMAL, HIGH }
    enum class DestinationKind { APP_DEFAULT, SAF_TREE }
    enum class Source { MANUAL, RULE, CURRENT_DEFAULT }
    enum class Rejection { INVALID_MANUAL_DESTINATION, NO_TRUSTED_DESTINATION }

    /** destinationKey is opaque to the policy; it must not be a raw filesystem path. */
    data class Destination(
        val destinationKey: String,
        val kind: DestinationKind,
        /** Set only after the caller verifies a persisted writable SAF tree grant. */
        val writableGrantVerified: Boolean = false,
    )

    /** All non-null match fields are conjunctive. At least one constraint is required. */
    data class Rule(
        val id: String,
        val exactHost: String? = null,
        val extension: String? = null,
        val minimumBytes: Long? = null,
        val maximumBytes: Long? = null,
        val destination: Destination,
        val priority: Priority? = null,
    )

    data class Input(val host: String?, val filename: String?, val knownBytes: Long?)

    data class Selection(
        val destination: Destination?,
        val source: Source?,
        val matchedRuleId: String? = null,
        val rejection: Rejection? = null,
        val priority: Priority? = null,
    )

    /**
     * Manual choice wins even when invalid: an untrusted manual target returns no selection rather
     * than silently routing the download to another rule or folder. Rules use list/authored order.
     */
    fun select(
        input: Input,
        rules: List<Rule>,
        currentDefault: Destination,
        manual: Destination? = null,
    ): Selection {
        if (manual != null) {
            return if (trusted(manual)) Selection(manual, Source.MANUAL)
            else Selection(null, null, rejection = Rejection.INVALID_MANUAL_DESTINATION)
        }
        if (rules.size <= MAX_RULES) {
            val ids = hashSetOf<String>()
            for (rule in rules) {
                if (!validRule(rule) || !ids.add(rule.id)) continue
                if (matches(rule, input)) {
                    if (trusted(rule.destination)) return Selection(rule.destination, Source.RULE, rule.id, priority = rule.priority)
                    // Do not let a revoked/invalid matched destination silently select another rule.
                    break
                }
            }
        }
        return if (trusted(currentDefault)) Selection(currentDefault, Source.CURRENT_DEFAULT)
        else Selection(null, null, rejection = Rejection.NO_TRUSTED_DESTINATION)
    }

    fun canonicalHost(value: String?): String? {
        if (value.isNullOrBlank() || value.length > 512 || value.any(Char::isISOControl) ||
            value.contains("://") || '/' in value || '@' in value || ':' in value || '*' in value) return null
        val host = value.trimEnd('.').takeIf { it.isNotBlank() } ?: return null
        return runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }
            .getOrNull()
            ?.takeIf { it.length <= 253 && it.split('.').all { label ->
                label.isNotEmpty() && label.length <= 63 && label.firstOrNull()?.isLetterOrDigit() == true &&
                    label.lastOrNull()?.isLetterOrDigit() == true
            } }
    }

    private fun matches(rule: Rule, input: Input): Boolean {
        val ruleHost = rule.exactHost?.let(::canonicalHost)
        if (rule.exactHost != null && (ruleHost == null || canonicalHost(input.host) != ruleHost)) return false
        val ruleExtension = rule.extension?.let(::canonicalExtension)
        if (rule.extension != null && (ruleExtension == null || extensionOf(input.filename) != ruleExtension)) return false
        if (rule.minimumBytes != null || rule.maximumBytes != null) {
            val bytes = input.knownBytes?.takeIf { it >= 0L } ?: return false
            if (rule.minimumBytes?.let { bytes < it } == true || rule.maximumBytes?.let { bytes > it } == true) return false
        }
        return true
    }

    fun validRule(rule: Rule): Boolean {
        if (rule.id.isBlank() || rule.id.length > MAX_ID_CHARS || rule.id.any(Char::isISOControl)) return false
        if (rule.exactHost == null && rule.extension == null && rule.minimumBytes == null && rule.maximumBytes == null) return false
        if (rule.exactHost != null && canonicalHost(rule.exactHost) == null) return false
        if (rule.extension != null && canonicalExtension(rule.extension) == null) return false
        if (rule.minimumBytes?.let { it < 0L } == true || rule.maximumBytes?.let { it < 0L } == true) return false
        if (rule.minimumBytes != null && rule.maximumBytes != null && rule.minimumBytes > rule.maximumBytes) return false
        // A syntactically valid rule with a revoked grant may still match; select() then stops
        // at that first authored match and falls back to the current default.
        return rule.destination.kind == DestinationKind.SAF_TREE
    }

    private fun trusted(destination: Destination): Boolean =
        validDestinationKey(destination.destinationKey) && when (destination.kind) {
            DestinationKind.APP_DEFAULT -> true
            DestinationKind.SAF_TREE -> destination.writableGrantVerified
        }

    private fun validDestinationKey(value: String): Boolean = value.isNotBlank() &&
        value.length <= MAX_DESTINATION_KEY_CHARS && !value.any(Char::isISOControl) &&
        !value.contains("..") && '/' !in value && '\\' !in value

    private fun canonicalExtension(value: String): String? {
        val extension = value.removePrefix(".").lowercase(Locale.ROOT)
        return extension.takeIf { it.isNotBlank() && it.length <= 16 && it.all { ch -> ch.isLetterOrDigit() } }
    }

    private fun extensionOf(filename: String?): String? {
        if (filename.isNullOrBlank() || filename.length > MAX_FILENAME_CHARS || '/' in filename ||
            '\\' in filename || filename == "." || filename == ".." || filename.any(Char::isISOControl)) return null
        val dot = filename.lastIndexOf('.')
        if (dot <= 0 || dot == filename.lastIndex) return null
        return canonicalExtension(filename.substring(dot + 1))
    }

    private const val MAX_FILENAME_CHARS = 512
}
