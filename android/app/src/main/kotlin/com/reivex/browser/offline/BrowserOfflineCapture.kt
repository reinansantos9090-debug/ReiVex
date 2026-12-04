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
