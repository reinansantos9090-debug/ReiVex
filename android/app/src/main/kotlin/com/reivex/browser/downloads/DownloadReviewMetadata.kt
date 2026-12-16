package com.reivex.browser.downloads

import java.net.HttpURLConnection
import java.util.Locale

internal data class DownloadReviewMetadata(val url: String, val headersOnly: Boolean)

/** The external player can supply an exact URL whose path is not a filename. */
internal fun externalReviewUrl(action: String?, data: String?, sharedText: String?): String? {
    fun exact(raw: String?): String? = raw?.trim()?.takeIf {
        it.length in 10..16384 && runCatching { DownloadHttp.validateUrl(it) }.isSuccess
    }
    val uri = exact(data)
    return when (action) {
        android.content.Intent.ACTION_VIEW -> uri
        android.content.Intent.ACTION_SEND -> {
            val text = exact(sharedText)
            when {
                text != null && (uri == null || uri == text) -> text
                sharedText.isNullOrBlank() -> uri
                else -> null
            }
        }
        else -> null
    }
}

internal fun requiresExternalHeaderReview(isView: Boolean, url: String): Boolean =
    isView || DownloadSignedLinkPolicy.avoidPrefetch(url) ||
        !(directReviewMayStartWithoutSize(url) ||
            DownloadSourceSelection.kind(url) == DownloadSourceSelection.Kind.DIRECT_FILE)

internal fun reviewShouldShowPageWarning(url: String, externalReview: Boolean, metadata: DownloadSizeProbe.Result?): Boolean =
    url.isNotBlank() && if (externalReview) metadata?.responsePage == true
    else DownloadSourceSelection.kind(url) == DownloadSourceSelection.Kind.PAGE_OR_GATEWAY

internal fun isExternalReviewPageResponse(status: Int, mime: String?, disposition: String?): Boolean =
    status == HttpURLConnection.HTTP_OK &&
        mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT) in
            setOf("text/html", "application/xhtml+xml") &&
        !DownloadPublicationPolicy.namedHtmlAttachment(disposition)

internal fun hlsHintAppliesToReviewUrl(hlsHint: Boolean, url: String, initialUrl: String): Boolean =
    hlsHint && url.trim() == initialUrl.trim()

internal fun planDownloadReviewMetadata(
    raw: String, fromBrowser: Boolean, hlsHint: Boolean, externalReview: Boolean = false,
    explicitRefresh: Boolean = false, inputRevision: Int = 0,
): DownloadReviewMetadata? {
    val url = raw.trim()
    val uri = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return null
    // A protected external preview is HEAD-only; never consume the file while opening the editor.
    if (externalReview) return DownloadReviewMetadata(url, headersOnly = true)
        .takeIf { inputRevision == 0 || explicitRefresh }
    val path = uri.path.orEmpty()
    val hls = hlsHint || path.endsWith(".m3u8", ignoreCase = true)
    val dash = path.endsWith(".mpd", ignoreCase = true)
    // A browser offer or an explicit installable package does not need a body
    // probe just to show its size. Keep the existing generic manual fallbacks.
    val packagePath = DownloadFileKind.extension(path) in setOf("apk", "apks", "apkm", "xapk", "aab")
    val headersOnly = !hls && (packagePath || DownloadSignedLinkPolicy.avoidPrefetch(url) || (fromBrowser && !dash))
    return DownloadReviewMetadata(url, headersOnly)
}

/** Size provided by the originating page belongs only to the untouched review session. */
internal fun initialDownloadReviewSize(
    provided: DownloadSizeProbe.Result?, inputRevision: Int,
): DownloadSizeProbe.Result? = provided.takeIf { inputRevision == 0 }

/** An already identified file can be confirmed without waiting for optional server metadata. */
internal fun directReviewMayStartWithoutSize(raw: String): Boolean {
    val uri = runCatching { DownloadHttp.validateUrl(raw) }.getOrNull() ?: return false
    // Use the original path, not a filename supplied in a query on a landing page.
    val name = uri.path.orEmpty().substringAfterLast('/')
    return DownloadFileKind.isOrdinaryFileName(name) &&
        DownloadFileKind.extension(name) !in setOf("html", "htm", "xml", "json")
}

/** Extract only an explicit response filename. URL and MIME guesses are ordinary suggestions. */
internal fun directReviewDispositionName(
    status: Int, length: Long, contentRange: String?, mime: String?, disposition: String?,
    sourceUrl: String, endpointUrl: String, contentEncoding: String?,
): String? {
    if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) return null
    if (contentEncoding != null && !contentEncoding.equals("identity", ignoreCase = true)) return null
    if (status == HttpURLConnection.HTTP_PARTIAL) {
        val range = DownloadHttp.range(contentRange) ?: return null
        if (range.start != 0L || (length >= 0 && length != range.end - range.start + 1)) return null
    }
    val type = mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    if (type in setOf("text/html", "application/xhtml+xml", "application/vnd.ms-sstr+xml") ||
        type.contains("mpegurl") || type.contains("dash+xml")) return null
    for (url in listOf(sourceUrl, endpointUrl)) {
        val path = runCatching { DownloadHttp.validateUrl(url).path.orEmpty() }.getOrNull() ?: return null
        if (DownloadFileKind.extension(path) in setOf("m3u8", "mpd")) return null
    }
    DownloadResourceIdentity.authoritativeName(disposition) ?: return null
    // The engine uses the same normalization for declared names, including filename* and MIME suffixes.
    return DownloadResourceIdentity.bestName(disposition, sourceUrl, mime)
        ?.takeIf { it.length <= 200 && it.none { char -> char == '/' || char == '\\' || char.isISOControl() } }
        ?.takeUnless { DownloadFileKind.extension(it) in setOf("m3u8", "mpd") }
}

/** The displayed free-space value is valid only for the app's default public destination. */
internal fun downloadReviewAvailableBytes(storageBytes: Long?, effectiveDestination: String): Long? =
    storageBytes?.takeIf { it >= 0L && effectiveDestination.isBlank() }

internal data class DownloadReviewFolderLabel(val uri: String, val label: String?)

internal data class DirectDownloadReviewName(val before: String, val accepted: String) {
    fun restore(current: String, userChoseName: Boolean): String =
        if (!userChoseName && current == accepted) before else current
}

/** Values used to render the dialog and carried by its confirmation callback. */
internal data class DisplayedDownloadReview(
    val name: String, val destination: String, val folderLabel: DownloadReviewFolderLabel?, val suggestedByRule: Boolean,
) {
    val resolvedLabel: String? get() = folderLabel?.takeIf { it.uri == destination }
        ?.label?.takeIf(String::isNotBlank)
    val folderLookupFailed: Boolean get() = folderLabel?.uri == destination && resolvedLabel == null
    val usesUnlabeledDestination: Boolean get() =
        destination.isNotBlank() && !suggestedByRule && resolvedLabel == null
    val canConfirm: Boolean get() = destination.isBlank() || resolvedLabel != null || usesUnlabeledDestination

    enum class Confirmation { READY, DESTINATION_CHANGED, NAME_CHANGED, FOLDER_UNIDENTIFIED }

    fun confirm(currentName: String, currentDestination: String, currentSuggestedByRule: Boolean): Confirmation =
        when {
            destination != currentDestination || suggestedByRule != currentSuggestedByRule -> Confirmation.DESTINATION_CHANGED
            name != currentName -> Confirmation.NAME_CHANGED
            !canConfirm -> Confirmation.FOLDER_UNIDENTIFIED
            else -> Confirmation.READY
        }
}

internal fun suggestedDownloadReviewName(
    current: String, metadataName: String?, directDispositionName: String?, canSuggestName: Boolean,
): String {
    if (!canSuggestName || Regex("""(?i)(?:epis[oó]dio|episode|ep)[\s._-]*\d+""").containsMatchIn(current))
        return current
    val declared = directDispositionName?.takeUnless(DownloadIdentity::isGenericMediaName)
    if (declared != null) return declared
    if (metadataName.isNullOrBlank()) return current
    val currentStem = current.substringBeforeLast('.', current)
    val suggestedStem = metadataName.substringBeforeLast('.', metadataName)
    val currentExtension = DownloadFileKind.extension(current)
    val suggestedExtension = DownloadFileKind.extension(metadataName)
    // A specific extension is useful evidence even when both filenames carry a
    // generic CDN stem such as "v". Never replace a user's explicit name.
    if (DownloadIdentity.isGenericMediaName(current) &&
        DownloadIdentity.isGenericMediaName(metadataName) &&
        currentExtension.isBlank() &&
        suggestedExtension in DownloadContainerDetector.knownExtensions &&
        currentStem.equals(suggestedStem, true)) return metadataName
    if (DownloadIdentity.isGenericMediaName(metadataName)) return current
    return if (DownloadIdentity.isGenericMediaName(current) || currentStem.equals(suggestedStem, true))
        metadataName else current
}
