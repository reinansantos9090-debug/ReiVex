package com.reivex.browser.offline

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal fun browserOfflineStore(context: Context, workspace: String) =
    BrowserOfflineStore(File(context.noBackupFilesDir, "offline-pages"), workspace)

/** Caller checks the active profile and disallows capture from private sessions. */
internal suspend fun saveBrowserOfflinePage(
    web: WebView,
    workspace: String,
    allowRefreshSource: Boolean,
    revisionParentId: String? = null,
    archiveTimeoutMillis: Long? = null,
    onArchiveAccepted: (() -> Unit)? = null,
    captureStillCurrent: (() -> Boolean)? = null,
): OfflinePage {
    val url = web.url ?: throw IOException("No loaded page")
    val site = offlineSite(url) ?: throw IOException("Unsupported page")
    val title = web.title.orEmpty()
    val store = browserOfflineStore(web.context.applicationContext, workspace)
    var reserved: File? = null
    try {
        val temp = withContext(Dispatchers.IO) { store.reserve().also { reserved = it } }
        if (captureStillCurrent?.invoke() == false || web.url != url) {
            throw IOException("Page changed before capture")
        }
        val archive: suspend () -> String? = {
            suspendCancellableCoroutine { continuation ->
                web.saveWebArchive(temp.absolutePath, false) { saved ->
                    if (continuation.isActive) continuation.resume(saved) else temp.delete()
                }
            }
        }
        val result = if (archiveTimeoutMillis == null) archive()
            else withTimeoutOrNull(archiveTimeoutMillis) { archive() }
        if (captureStillCurrent?.invoke() == false || result != temp.absolutePath || web.url != url) {
            throw IOException("Page changed or was not saved")
        }
        onArchiveAccepted?.invoke()
        return withContext(Dispatchers.IO) {
            store.commitBrowserCapture(temp, title, site,
                url.takeIf { allowRefreshSource }, false, revisionParentId)
        }
    } finally {
        reserved?.delete()
    }
}

/** A local text snapshot, using the same isolated storage and quota as a full page. */
internal suspend fun saveBrowserOfflineArticle(
    context: Context,
    workspace: String,
    site: String,
    document: com.reivex.browser.downloads.BrowserReaderDocument,
    sourceUrl: String? = null,
    revisionParentId: String? = null,
): OfflinePage = withContext(Dispatchers.IO) {
    val store = browserOfflineStore(context.applicationContext, workspace)
    val temp = store.reserve()
    try {
        temp.writeText(offlineArticleArchive(document), Charsets.US_ASCII)
        store.commitBrowserCapture(temp, document.title, site, sourceUrl, true, revisionParentId)
    } finally {
        temp.delete()
    }
}

private fun BrowserOfflineStore.commitBrowserCapture(
    temp: File,
    title: String,
    site: String,
    documentUrl: String?,
    isArticle: Boolean,
    revisionParentId: String?,
): OfflinePage {
    val source = OfflinePageVersionPolicy.validatedSourceUrl(documentUrl)
    return if (revisionParentId == null) finishLocalNormalPage(temp, title, site, source, isArticle)
    else finishTopLevelVersion(temp, revisionParentId, title,
        source ?: throw IOException("The source is no longer suitable for refreshing."),
        isArticle, userConfirmed = true, topLevelCaptureSucceeded = true)
}

internal fun offlineArticleArchive(document: com.reivex.browser.downloads.BrowserReaderDocument): String {
    val boundary = "reivex-reader-v1"
    val location = "https://reivex.invalid/offline-article"
    val html = buildString {
        append("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        append("<title>").append(android.text.TextUtils.htmlEncode(document.title)).append("</title>")
        append("<style>html{color-scheme:light dark}body{max-width:68ch;margin:1.25rem auto;padding:0 1rem;font:1.1rem/1.55 system-ui,sans-serif;overflow-wrap:anywhere}</style>")
        append("</head><body><main><h1>").append(android.text.TextUtils.htmlEncode(document.title)).append("</h1>")
        document.blocks.forEach { block ->
            val tag = if (block.heading) "h2" else "p"
            append("<").append(tag).append(">").append(android.text.TextUtils.htmlEncode(block.text))
                .append("</").append(tag).append(">")
        }
        append("</main></body></html>")
    }
    val encoded = android.util.Base64.encodeToString(html.toByteArray(), android.util.Base64.NO_WRAP)
        .chunked(76).joinToString("\r\n")
    return "MIME-Version: 1.0\r\nSnapshot-Content-Location: $location\r\n" +
        "Content-Type: multipart/related; type=\"text/html\"; boundary=\"$boundary\"\r\n\r\n" +
        "--$boundary\r\nContent-Type: text/html; charset=UTF-8\r\n" +
        "Content-Transfer-Encoding: base64\r\nContent-Location: $location\r\n\r\n" +
        "$encoded\r\n--$boundary--\r\n"
}
