package com.reivex.browser.downloads

import java.util.Locale

internal enum class DownloadCategory(val label: String) {
    VIDEO("Vídeos"),
    AUDIO("Áudio"),
    IMAGE("Imagens"),
    DOCUMENT("Documentos"),
    ARCHIVE("Compactados"),
    APP("Aplicativos"),
    OTHER("Outros");

    companion object {
        private val mimeTypes = mapOf(
            DOCUMENT to setOf("application/pdf", "application/epub+zip", "application/rtf",
                "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint"),
            ARCHIVE to setOf("application/zip", "application/gzip", "application/x-gzip",
                "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed",
                "application/x-tar", "application/x-bzip2", "application/x-xz"),
            APP to setOf("application/vnd.android.package-archive", "application/x-msdownload", "application/x-apple-diskimage"),
        )
        private val extensions = mapOf(
            VIDEO to setOf("mp4", "mkv", "webm", "mov", "avi", "ts", "m2ts", "flv", "mpeg", "mpg", "wmv", "3gp", "m4v"),
            AUDIO to setOf("mp3", "aac", "opus", "ogg", "oga", "flac", "wav", "m4a", "aiff", "aif", "wma", "alac", "mid", "midi"),
            IMAGE to setOf("png", "jpg", "jpeg", "webp", "gif", "avif", "heic", "bmp", "svg", "tiff", "tif", "ico", "heif"),
            DOCUMENT to setOf("txt", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt",
                "ods", "odp", "rtf", "csv", "md", "epub", "srt", "vtt", "ass", "ssa", "ttml"),
            ARCHIVE to setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz", "zst"),
            APP to setOf("apk", "apks", "apkm", "xapk", "aab", "exe", "msi", "dmg", "deb", "rpm", "jar"),
        )

        fun from(mime: String, filename: String): DownloadCategory {
            val normalized = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            val extension = filename.trim().substringAfterLast('.', "").lowercase(Locale.ROOT)
            val byExtension = extensions.entries.firstOrNull { extension in it.value }?.key
            return when {
                normalized.startsWith("video/") -> VIDEO
                normalized.startsWith("audio/") -> AUDIO
                normalized.startsWith("image/") -> IMAGE
                normalized.startsWith("text/") ||
                    normalized.startsWith("application/vnd.openxmlformats-officedocument.") ||
                    normalized.startsWith("application/vnd.oasis.opendocument.") -> DOCUMENT
                // APK and office containers can be served as generic ZIP archives.
                normalized in mimeTypes.getValue(ARCHIVE) && byExtension in setOf(APP, DOCUMENT) -> byExtension ?: ARCHIVE
                else -> mimeTypes.entries.firstOrNull { normalized in it.value }?.key ?: byExtension ?: OTHER
            }
        }
    }
}

internal fun downloadLibraryMatches(
    state: String,
    mime: String,
    filename: String,
    category: DownloadCategory?,
    search: String,
    includeCancelled: Boolean,
): Boolean = (includeCancelled || state != "CANCELLED") &&
    (search.isBlank() || filename.contains(search.trim(), ignoreCase = true)) &&
    (category == null || DownloadCategory.from(mime, filename) == category)
