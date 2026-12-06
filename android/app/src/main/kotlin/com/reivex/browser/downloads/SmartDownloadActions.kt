package com.reivex.browser.downloads

import android.content.Context
import android.content.Intent
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class CopiedLinkAction { BROWSER, REVIEW, QUEUE }

internal fun copiedLinkAction(url: String, openPages: Boolean, skipEditor: Boolean): CopiedLinkAction {
    val verified = BrowserNavigationUxPolicy.linkTarget(url) ?: return CopiedLinkAction.REVIEW
    val parsed = runCatching { DownloadHttp.validateUrl(verified) }.getOrNull() ?: return CopiedLinkAction.REVIEW
    val extension = DownloadFileKind.extension(parsed.path.orEmpty())
    val kind = DownloadSourceSelection.kind(verified)
    val definitePage = kind == DownloadSourceSelection.Kind.PAGE_OR_GATEWAY &&
        (extension in setOf("html", "htm") ||
            (parsed.path.orEmpty() in setOf("", "/") && parsed.rawQuery == null &&
                parsed.rawFragment == null))
    return when {
        openPages && definitePage -> CopiedLinkAction.BROWSER
        skipEditor && parsed.scheme.equals("https", true) && parsed.rawQuery == null &&
            parsed.rawFragment == null && (kind == DownloadSourceSelection.Kind.DIRECT_FILE ||
                (DownloadFileKind.isOrdinaryFileName(parsed.path) && !DownloadSourceSelection.clearlyPage(verified))) &&
            DownloadCategory.from("", parsed.path.orEmpty()) in
                setOf(DownloadCategory.VIDEO, DownloadCategory.AUDIO, DownloadCategory.IMAGE,
                    DownloadCategory.DOCUMENT, DownloadCategory.ARCHIVE) -> CopiedLinkAction.QUEUE
        else -> CopiedLinkAction.REVIEW
    }
}

internal fun smartBrowserIntent(context: Context, url: String): Intent =
    Intent(context, DownloadBrowserActivity::class.java).putExtra("url", url)

internal fun smartEditorIntent(context: Context, url: String): Intent =
    Intent(context, DownloadsActivity::class.java).putExtra("downloadUrl", url)

/** Only called from our visible UI after the user has tapped the file action. */
internal suspend fun queueCopiedFile(context: Context, url: String): Boolean = withContext(Dispatchers.IO) {
    val settings = SmartDownloadClipboard(context)
    if (!settings.isEnabled() || copiedLinkAction(url, settings.opensBrowser(), settings.skipsEditor()) != CopiedLinkAction.QUEUE)
        return@withContext false
    val store = DownloadStore(context)
    store.ready()
    val name = DownloadResourceIdentity.fromUrl(url)?.takeIf {
        DownloadFileKind.extension(it) == DownloadFileKind.extension(DownloadHttp.validateUrl(url).path.orEmpty())
    } ?: return@withContext false
    val destination = ReiVexPreferences(context).getPreference(DOWNLOAD_DEFAULT_DESTINATION, "")
    if (destination.isNotBlank()) {
        val tree = selectedDownloadTree(context, destination) ?: return@withContext false
        val folder = DocumentFile.fromTreeUri(context, tree) ?: return@withContext false
        if (!folder.isDirectory || !folder.canWrite()) return@withContext false
        if (folder.findFile(name) != null) return@withContext false
    }
    // Protected/special sources still go through the normal review and auth flow.
    if (store.profile(url).length() != 0) return@withContext false
    val existing = store.existingForUrl(url)
    if (existing != null) return@withContext !settings.reviewsDuplicates()
    if (store.all().any {
            it.state != "CANCELLED" && it.name.equals(name, ignoreCase = true) &&
                it.json.optString("destination") == destination
        }) return@withContext false
    val start = settings.startsAutomatically()
    store.enqueue(url, name, destination, "", "SHA-256", emptyMap(),
        preserveExisting = true, initialPaused = !start)
    DownloadSnapshots.refresh(context)
    if (start) DownloadScheduling.schedule(context)
    true
}

internal fun smartDistinctFilename(
    requested: String,
    exactIncomingBytes: Long?,
    existing: List<Pair<String, Long?>>,
): String {
    if (exactIncomingBytes == null || exactIncomingBytes <= 0L) return requested
    val conflicts = existing.filter { it.first.equals(requested, ignoreCase = true) }
    if (conflicts.isEmpty() || conflicts.any { it.second == null || it.second == exactIncomingBytes }) return requested
    val stem = requested.substringBeforeLast('.', requested)
    val ext = if (stem.length == requested.length) "" else requested.substring(stem.length)
    val taken = existing.mapTo(mutableSetOf()) { it.first.lowercase(java.util.Locale.ROOT) }
    for (index in 2..999) {
        val suffix = " ($index)"
        val candidate = stem.take((200 - ext.length - suffix.length).coerceAtLeast(1)) + suffix + ext
        if (candidate.length <= 200 && candidate.lowercase(java.util.Locale.ROOT) !in taken) return candidate
    }
    return requested
}
