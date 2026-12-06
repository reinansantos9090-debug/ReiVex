package com.reivex.browser.offline

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Non-exported provider, with only per-preview capability URLs and read-only descriptors. */
class OfflinePageProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = if (resolve(uri) != null) "multipart/related" else null
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val file = resolve(uri) ?: throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor? {
        val file = resolve(uri) ?: return null
        val cols = projection?.map { it }?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> "pagina.mhtml"; OpenableColumns.SIZE -> file.length(); else -> null } })
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    private fun resolve(uri: Uri): File? {
        val owner = context?.packageName ?: return null
        val token = matchingToken(owner, uri) ?: return null
        val grant = active[token] ?: return null
        if (grant.until <= SystemClock.elapsedRealtime()) {
            active.remove(token, grant)
            return null
        }
        return grant.file.takeIf(File::isFile)
    }

    internal companion object {
        private const val SUFFIX = ".offline-pages"
        private data class Grant(val file: File, val until: Long)
        private val active = ConcurrentHashMap<String, Grant>()
        fun issue(packageName: String, file: File, now: Long = SystemClock.elapsedRealtime()): Uri {
            active.entries.removeIf { it.value.until < now }
            val token = UUID.randomUUID().toString()
            active[token] = Grant(file, now + 15 * 60_000L)
            return Uri.Builder().scheme("content").authority(packageName + SUFFIX).appendPath(token)
                .appendPath("pagina.mhtml").build()
        }
        fun revoke(packageName: String, uri: Uri) { matchingToken(packageName, uri)?.let { active.remove(it) } }
        private fun matchingToken(packageName: String, uri: Uri): String? {
            if (uri.scheme != "content" || uri.authority != packageName + SUFFIX || uri.query != null || uri.fragment != null) return null
            val paths = uri.pathSegments
            if (paths.size != 2 || paths.last() != "pagina.mhtml") return null
            return paths[0].takeIf { it.length == 36 }
        }
    }
}
