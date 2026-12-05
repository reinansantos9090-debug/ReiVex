package com.reivex.browser.downloads

import java.net.URI
import java.util.Locale

internal object DownloadNamingRules {
    const val LIMIT = 12
    private const val MAX_URL_LENGTH = 16_384
    private val manifests = setOf("m3u8", "mpd")

    data class Rule(
        val host: String?, val extension: String?, val operation: DownloadRenameRule.Operation,
        val minimumBytes: Long? = null, val maximumBytes: Long? = null,
    ) {
        fun matchesSize(bytes: Long?): Boolean {
            if (minimumBytes == null && maximumBytes == null) return true
            return bytes != null && bytes > 0 && (minimumBytes == null || bytes >= minimumBytes) &&
                (maximumBytes == null || bytes <= maximumBytes)
        }
    }

    // Some providers label URL hints "exact" for display. These are observations of the response.
    private val observedSizeSources = setOf(
        "webview-content-length", "headers-only", "signed-range", "get_open_range", "head", "get_range", "get",
        "http-suffix", "http-multipart", "http-unsatisfied", "http-etag", "gcs-public-object", "webdav-propfind",
    )

    fun confirmedSize(bytes: Long?, exact: Boolean, source: String?, probedUrl: String, currentUrl: String): Long? =
        bytes?.takeIf { it > 0 && exact && source in observedSizeSources && currentUrl.isNotBlank() &&
            probedUrl == currentUrl }


    fun validated(
        host: String?, extension: String?, operation: DownloadRenameRule.Operation,
        minimumBytes: Long? = null, maximumBytes: Long? = null,
    ): Rule? {
        if (minimumBytes != null && minimumBytes < 0 || maximumBytes != null && maximumBytes < 0 ||
            minimumBytes != null && maximumBytes != null && minimumBytes > maximumBytes) return null
        val canonicalHost = host?.let { DownloadDestinationRulePolicy.canonicalHost(it) ?: return null }
        val canonicalExtension = extension?.let { canonicalExtension(it) ?: return null }
        if (canonicalHost == null && canonicalExtension == null) return null
        val literals = when (operation) {
            is DownloadRenameRule.Operation.Prefix -> listOf(operation.literal)
            is DownloadRenameRule.Operation.SuffixBeforeExtension -> listOf(operation.literal)
            is DownloadRenameRule.Operation.ReplaceLiteral -> listOf(operation.find, operation.replacement)
        }
        if (literals.any { value -> value.any { it.category == CharCategory.FORMAT } }) return null
        val status = DownloadRenameRule.preview("arquivo-exemplo.pdf", enabled = true, operation).status
        if (status !in setOf(DownloadRenameRule.Status.READY, DownloadRenameRule.Status.NOT_APPLICABLE,
                DownloadRenameRule.Status.UNCHANGED)) return null
        return Rule(canonicalHost, canonicalExtension, operation, minimumBytes, maximumBytes)
    }

    fun suggest(
        rules: List<Rule>,
        url: String,
        baseName: String,
        newFileReview: Boolean,
        userChoseName: Boolean,
        confirmedSize: Long? = null,
    ): DownloadRenameRule.Preview? {
        if (!newFileReview || userChoseName || rules.size !in 1..LIMIT ||
            url.length !in 1..MAX_URL_LENGTH || baseName.length !in 1..DownloadRenameRule.MAX_FILENAME_LENGTH) return null
        val address = runCatching { URI(url) }.getOrNull() ?: return null
        if (address.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || address.rawUserInfo != null) return null
        val host = DownloadDestinationRulePolicy.canonicalHost(address.host) ?: return null
        val extension = extensionOf(baseName)
        if (extension in manifests || extensionOf(address.path.orEmpty().substringAfterLast('/')) in manifests) return null
        val rule = rules.firstOrNull { rule ->
            validated(rule.host, rule.extension, rule.operation, rule.minimumBytes, rule.maximumBytes) == rule &&
                (rule.host == null || rule.host == host) &&
                (rule.extension == null || rule.extension == extension) && rule.matchesSize(confirmedSize)
        } ?: return null
        return DownloadRenameRule.preview(baseName, enabled = true, rule.operation)
            .takeIf { it.status == DownloadRenameRule.Status.READY }
    }

    private fun extensionOf(name: String) =
        name.lastIndexOf('.').takeIf { it > 0 }?.let { canonicalExtension(name.substring(it + 1)) }

    private fun canonicalExtension(value: String): String? = value.removePrefix(".").lowercase(Locale.ROOT)
        .takeIf { it.length in 1..16 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
}
