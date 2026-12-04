package com.reivex.browser.filehub

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle

/** Only called by the local sharing UI in response to a deliberate tap. */
internal object ExplicitNearbyClipboard {
    fun text(context: Context, maxUtf8Bytes: Int): String? = runCatching {
        val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
        if (clip == null || clip.itemCount < 1) return@runCatching null
        // No coerceToText: an unexpected content URI must not trigger a read.
        val value = clip.getItemAt(0).text ?: return@runCatching null
        if (value.length > maxUtf8Bytes) return@runCatching null
        value.toString().takeIf { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= maxUtf8Bytes }
    }.getOrNull()

    fun copy(context: Context, label: String, value: String): Boolean = runCatching {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        val clip = ClipData.newPlainText(label, value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        manager.setPrimaryClip(clip)
        true
    }.getOrDefault(false)
}
