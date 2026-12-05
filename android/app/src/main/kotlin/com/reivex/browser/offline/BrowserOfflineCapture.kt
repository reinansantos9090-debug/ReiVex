package com.reivex.browser.offline

import android.content.Context
import android.webkit.WebView
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal fun browserOfflineStore(context: Context, workspace: String) =
    BrowserOfflineStore(File(context.noBackupFilesDir, "offline-pages"), workspace)

/** Caller checks the active profile and disallows capture from private sessions. */
internal suspend fun saveBrowserOfflinePage(web: WebView, workspace: String): OfflinePage {
    val url = web.url ?: throw IOException("No loaded page")
    val site = offlineSite(url) ?: throw IOException("Unsupported page")
    val title = web.title.orEmpty()
    val store = browserOfflineStore(web.context.applicationContext, workspace)
    val temp = withContext(Dispatchers.IO) { store.reserve() }
    try {
        val result = suspendCancellableCoroutine<String?> { continuation ->
            web.saveWebArchive(temp.absolutePath, false) { saved ->
                if (continuation.isActive) continuation.resume(saved) else temp.delete()
            }
        }
        if (result != temp.absolutePath || web.url != url) throw IOException("Page changed or was not saved")
        return withContext(Dispatchers.IO) { store.finish(temp, title, site) }
    } finally {
        temp.delete()
    }
}

/** A local text snapshot, using the same isolated storage and quota as a full page. */
internal suspend fun saveBrowserOfflineArticle(
    context: Context,
    workspace: String,
    site: String,
    document: com.reivex.browser.downloads.BrowserReaderDocument,
): OfflinePage = withContext(Dispatchers.IO) {
    val store = browserOfflineStore(context.applicationContext, workspace)
    val temp = store.reserve()
    try {
        temp.writeText(offlineArticleArchive(document), Charsets.US_ASCII)
        store.finish(temp, document.title, site, isArticle = true)
    } finally {
        temp.delete()
    }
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
