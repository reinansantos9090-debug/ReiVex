package com.reivex.browser.torrent

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class TorrentCreationDocument(val uri: Uri, val name: String, val size: Long)

/** Read only the file explicitly selected through the system document picker. */
internal suspend fun readTorrentCreationDocument(resolver: ContentResolver, uri: Uri): TorrentCreationDocument =
    withContext(Dispatchers.IO) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Unsupported document")
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) throw IOException("Document unavailable")
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val name = (if (nameIndex >= 0) cursor.getString(nameIndex) else null)
                ?.takeIf { it.isNotBlank() } ?: throw IOException("Document name unavailable")
            if (sizeIndex < 0 || cursor.isNull(sizeIndex)) throw IOException("Document size unavailable")
            val size = cursor.getLong(sizeIndex)
            if (size <= 0) throw IOException("Empty document")
            TorrentCreationDocument(uri, name, size)
        } ?: throw IOException("Document metadata unavailable")
    }

/** Called only with a destination freshly returned by CreateDocument, distinct from the source. */
internal suspend fun exportTorrentCreation(
    resolver: ContentResolver,
    destination: Uri,
    sources: List<Uri>,
    bytes: ByteArray,
): Unit = withContext(Dispatchers.IO) {
    if (destination.scheme != ContentResolver.SCHEME_CONTENT || sources.isEmpty() || isTorrentSourceDestination(resolver, destination, sources) || bytes.isEmpty()) {
        throw IOException("Invalid torrent destination")
    }
    val output = resolver.openOutputStream(destination, "w") ?: throw IOException("Destination unavailable")
    output.use { it.write(bytes) }
}

private fun isTorrentSourceDestination(resolver: ContentResolver, destination: Uri, sources: List<Uri>): Boolean {
    if (destination in sources) return true
    val localSources = sources.filter { it.authority.equals(destination.authority, ignoreCase = true) }
    if (localSources.isEmpty()) return false
    val documentId = runCatching { DocumentsContract.getDocumentId(destination) }.getOrNull()
    if (documentId != null && localSources.any {
            runCatching { DocumentsContract.getDocumentId(it) }.getOrNull() == documentId
        }) return true
    val canonicalDestination = runCatching { resolver.canonicalize(destination) }.getOrNull()
    if (canonicalDestination != null && canonicalDestination in localSources) return true
    return localSources.any {
        val canonicalSource = runCatching { resolver.canonicalize(it) }.getOrNull()
        canonicalSource != null && (canonicalSource == destination || canonicalSource == canonicalDestination)
    }
}
