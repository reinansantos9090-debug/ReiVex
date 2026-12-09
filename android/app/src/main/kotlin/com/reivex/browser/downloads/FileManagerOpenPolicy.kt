package com.reivex.browser.downloads

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.reivex.browser.medialibrary.viewers.documentPreviewKind
import java.util.Locale

internal sealed interface FileManagerOpenRoute {
    data class Internal(val category: FileLibraryCategory) : FileManagerOpenRoute
    data object External : FileManagerOpenRoute
}

/** Conservative direct-reader routing: unknown or conflicting metadata goes to another app. */
internal fun fileManagerOpenRoute(mime: String?, name: String): FileManagerOpenRoute {
    val normalizedMime = mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
    val validMime = normalizedMime.matches(Regex("[a-z0-9._+-]+/[a-z0-9._+-]+"))
    val extension = normalizedLibraryExtension(name)
    val extensionCategory = when (extension) {
        in setOf("mp4", "m4v", "mkv", "mk3d", "webm", "avi", "mov", "mpeg", "mpg", "mpe",
            "ts", "m2ts", "mts", "3gp", "3gpp", "flv", "wmv") -> FileLibraryCategory.VIDEOS
        in setOf("mp3", "aac", "opus", "ogg", "flac", "wav", "m4a", "aiff", "wma") -> FileLibraryCategory.MUSIC
        in setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "heic", "bmp", "tif", "tiff", "svg") ->
            FileLibraryCategory.IMAGES
        in setOf("pdf", "epub", "txt", "md", "csv", "srt", "ass", "vtt", "log", "json", "xml", "html", "htm",
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf") -> FileLibraryCategory.DOCUMENTS
        in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst") -> FileLibraryCategory.OTHER
        in setOf("apk", "apks", "apkm", "xapk", "aab") -> FileLibraryCategory.APKS
        else -> null
    }
    val mimeCategory = if (!validMime) null else when {
        normalizedMime.startsWith("video/") || normalizedMime == "application/x-matroska" -> FileLibraryCategory.VIDEOS
        normalizedMime.startsWith("audio/") ||
            normalizedMime in setOf("application/ogg", "application/x-ogg", "application/x-flac") -> FileLibraryCategory.MUSIC
        normalizedMime.startsWith("image/") -> FileLibraryCategory.IMAGES
        normalizedMime == "application/pdf" || normalizedMime == "application/epub+zip" ||
            normalizedMime.startsWith("text/") ||
            normalizedMime in setOf("application/msword", "application/rtf",
                "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
                "application/vnd.oasis.opendocument.presentation") -> FileLibraryCategory.DOCUMENTS
        normalizedMime in setOf("application/zip", "application/x-7z-compressed", "application/vnd.rar",
            "application/x-rar-compressed", "application/gzip", "application/x-tar") -> FileLibraryCategory.OTHER
        normalizedMime == "application/vnd.android.package-archive" -> FileLibraryCategory.APKS
        else -> null
    }
    val genericMime = normalizedMime.isBlank() ||
        normalizedMime in setOf("*/*", "application/octet-stream", "binary/octet-stream", "application/unknown")
    val mimeSupported = when (mimeCategory) {
        FileLibraryCategory.VIDEOS, FileLibraryCategory.MUSIC -> true
        FileLibraryCategory.IMAGES -> normalizedMime != "image/svg+xml"
        FileLibraryCategory.DOCUMENTS -> documentPreviewKind(name, normalizedMime) != null
        else -> false
    }
    val extensionSupported = when (extensionCategory) {
        FileLibraryCategory.VIDEOS, FileLibraryCategory.MUSIC -> true
        FileLibraryCategory.IMAGES -> extension != "svg"
        FileLibraryCategory.DOCUMENTS -> documentPreviewKind(name, null) != null
        else -> false
    }

    if (mimeCategory != null && extensionCategory != null && mimeCategory != extensionCategory) {
        return FileManagerOpenRoute.External
    }
    if (mimeCategory != null && !mimeSupported) return FileManagerOpenRoute.External
    if (extensionCategory != null && !extensionSupported) return FileManagerOpenRoute.External
    if (mimeSupported) return FileManagerOpenRoute.Internal(requireNotNull(mimeCategory))
    if (genericMime && extensionSupported) {
        return FileManagerOpenRoute.Internal(requireNotNull(extensionCategory))
    }
    return FileManagerOpenRoute.External
}

/** Grant only read access to the already validated document URI, never to the whole tree. */
internal fun fileManagerExternalViewIntent(uri: Uri, name: String, mime: String?): Intent {
    val declared = mime.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        .takeIf { it.matches(Regex("[a-z0-9._+-]+/[a-z0-9._+-]+")) }
    // Providers often return a generic MIME. Keep explicit specific types
    // authoritative, and limit fallback to well-known single-file formats.
    val type = if (declared == null || declared in setOf(
            "application/octet-stream", "binary/octet-stream", "application/unknown",
        )
    ) when (normalizedLibraryExtension(name)) {
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        else -> declared ?: "application/octet-stream"
    } else declared
    return Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).apply {
        clipData = ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
