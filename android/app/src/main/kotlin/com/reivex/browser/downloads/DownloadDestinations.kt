package com.reivex.browser.downloads

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import androidx.documentfile.provider.DocumentFile

internal fun selectedDownloadTree(context: Context, value: String): Uri? {
    if (value.isBlank()) return null
    val uri = Uri.parse(value)
    if (uri.scheme != "content" || !DocumentsContract.isTreeUri(uri)) return null
    val grants = context.contentResolver.persistedUriPermissions.map {
        Triple(it.uri.toString(), it.isReadPermission, it.isWritePermission)
    }
    return uri.takeIf { hasDownloadTreeGrant(value, grants) }
}

internal fun persistDownloadTree(context: Context, uri: Uri) {
    require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri))
    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    val alreadyGranted = selectedDownloadTree(context, uri.toString()) != null
    val resolver = context.contentResolver
    resolver.takePersistableUriPermission(uri, flags)
    try {
        check(selectedDownloadTree(context, uri.toString()) != null)
        val folder = DocumentFile.fromTreeUri(context, uri)
        check(folder?.isDirectory == true && folder.canWrite())
    } catch (failure: Exception) {
        // Never revoke a grant already needed by existing queue items.
        if (!alreadyGranted) runCatching { resolver.releasePersistableUriPermission(uri, flags) }
        throw failure
    }
}

internal fun downloadTreeName(context: Context, value: String): String? = runCatching {
    val tree = selectedDownloadTree(context, value) ?: return null
    DocumentFile.fromTreeUri(context, tree)?.name
}.getOrNull()

/** Grant only the completed output and never pass an external app a raw file path. */
internal const val DOWNLOAD_DEFAULT_DESTINATION = "downloads.default_destination"

internal fun completedLegacyFile(context: Context, item: DownloadItem): File? {
    if (item.state != "COMPLETE" || item.output.isBlank()) return null
    val output = Uri.parse(item.output)
    if (output.scheme != "file") return null
    // The private legacy export is under this app-owned directory only.
    val storage = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
    val allowed = File(storage, "ReiVex").canonicalFile
    val target = output.path?.let { File(it).canonicalFile } ?: return null
    return target.takeIf { it.parentFile == allowed && it.isFile }
}

internal fun completedFileUri(context: Context, item: DownloadItem): Uri? {
    val uri = completedLibraryUri(context, item) ?: return null
    if (Uri.parse(item.output).scheme == "file") return uri.takeIf { completedLegacyFile(context, item) != null }
    return context.contentResolver.openFileDescriptor(uri, "r")?.use { uri }
}

/** File-library identity: the selected item is opened to check readability; other rows are lazy. */
internal fun completedLibraryUri(context: Context, item: DownloadItem): Uri? {
    if (item.state != "COMPLETE" || item.output.isBlank()) return null
    val uri = Uri.parse(item.output)
    return when (uri.scheme) {
        "content" -> uri.takeIf { !it.authority.isNullOrBlank() }
        "file" -> Uri.Builder().scheme("content").authority(context.packageName + ".downloads")
            // The app's provider verifies the canonical legacy directory and actual existence for access.
            .appendPath("completed").appendPath(item.id).build()
        else -> null
    }
}
