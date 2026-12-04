package com.reivex.browser.downloads

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import java.security.MessageDigest

internal class SmartDownloadClipboard(context: Context) {
    private val prefs = context.getSharedPreferences("download_clipboard", Context.MODE_PRIVATE)
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    fun isEnabled(): Boolean = prefs.getBoolean("suggest_copied_links", false)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("suggest_copied_links", enabled).apply()
    }

    fun showsNotification(): Boolean = prefs.getBoolean("clipboard_notification", false)
    fun setNotification(enabled: Boolean) { prefs.edit().putBoolean("clipboard_notification", enabled).apply() }
    fun acceptsAllLinks(): Boolean = prefs.getBoolean("clipboard_all_http", false)
    fun setAllLinks(enabled: Boolean) { prefs.edit().putBoolean("clipboard_all_http", enabled).apply() }
    fun excludedExtensions(): String = prefs.getString("clipboard_excluded_ext", "").orEmpty()
    fun setExcludedExtensions(value: String) { prefs.edit().putString("clipboard_excluded_ext", value.take(256)).apply() }

    fun opensBrowser(): Boolean = get("open_pages")
    fun setOpenBrowser(value: Boolean) = set("open_pages", value)
    fun skipsEditor(): Boolean = get("skip_editor")
    fun setSkipEditor(value: Boolean) = set("skip_editor", value)
    fun startsAutomatically(): Boolean = get("auto_start", true)
    fun setAutoStart(value: Boolean) = set("auto_start", value)
    fun reviewsDuplicates(): Boolean = get("review_duplicates", true)
    fun setReviewDuplicates(value: Boolean) = set("review_duplicates", value)
    fun renamesDistinctFiles(): Boolean = get("rename_distinct")
    fun setRenameDistinct(value: Boolean) = set("rename_distinct", value)
    fun silencesStatus(): Boolean = get("quiet_status")
    fun setQuietStatus(value: Boolean) = set("quiet_status", value)
    fun vibrates(): Boolean = get("capture_vibration")
    fun setVibration(value: Boolean) = set("capture_vibration", value)

    private fun get(key: String, fallback: Boolean = false): Boolean = prefs.getBoolean(key, fallback)
    private fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }

    fun addListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        clipboard?.addPrimaryClipChangedListener(listener)
    }
    fun removeListener(listener: ClipboardManager.OnPrimaryClipChangedListener) {
        clipboard?.removePrimaryClipChangedListener(listener)
    }

    /** Modern Android can expose a clipboard only to a focused app. The opt-in legacy
     * foreground service may observe it on API 24–28, while visibly active. */
    fun suggestion(hasFocus: Boolean, legacyMonitor: Boolean = false): String? {
        if ((!hasFocus && !(legacyMonitor && Build.VERSION.SDK_INT < 29 && showsNotification())) || !isEnabled()) return null
        return runCatching {
            val description = clipboard?.primaryClipDescription ?: return null
            if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
            ) return null
            val clip = clipboard?.primaryClip?.takeIf { it.itemCount == 1 } ?: return null
            if (clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return null
            val url = SmartDownloadLink.fromClipboard(clip.getItemAt(0).text, acceptsAllLinks(), excludedExtensions()) ?: return null
            url.takeUnless { fingerprint(it).contentEquals(lastHandled) }
        }.getOrNull()
    }

    fun freshlyAnnounced(url: String): Boolean {
        val id = fingerprint(url)
        if (id.contentEquals(lastAnnounced)) return false
        lastAnnounced = id
        return true
    }

    fun handled(url: String) {
        lastHandled = fingerprint(url)
    }

    private fun fingerprint(url: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))

    private companion object {
        // No URL or clipboard history is persisted. Remember one choice in this app session.
        var lastHandled: ByteArray? = null
        var lastAnnounced: ByteArray? = null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SmartDownloadSuggestion(url: String, actionLabel: String, accept: () -> Unit, dismiss: () -> Unit) {
    val host = runCatching { URI(url).host }.getOrNull().orEmpty()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Link de download copiado", style = MaterialTheme.typography.titleMedium)
        if (host.isNotBlank()) Text(host, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = accept, modifier = Modifier.heightIn(min = 48.dp)) { Text(actionLabel) }
            TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("Ignorar link") }
        }
    }
}
