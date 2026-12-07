package com.reivex.browser.downloads

import java.util.Locale

/** UI categories only: download filters and storage policies keep their existing classification. */
internal enum class FileLibraryCategory(val label: String, val description: String) {
    VIDEOS("Vídeos", "Animes, filmes e séries"),
    MUSIC("Músicas", "Artistas, álbuns e playlists"),
    IMAGES("Imagens", "Galeria e álbuns"),
    DOCUMENTS("Documentos", "PDF, EPUB e textos"),
    APKS("APKs", "Aplicativos e versões"),
    OTHER("Outros arquivos", "ZIP, RAR e demais formatos");

    companion object {
        fun classify(mime: String, name: String): FileLibraryCategory {
            val type = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
            val extension = normalizedLibraryExtension(name)
            if (type == "application/vnd.android.package-archive" || extension in setOf("apk", "apks", "apkm", "xapk", "aab")) {
                return APKS
            }
            return when (DownloadCategory.from(type, name)) {
                DownloadCategory.VIDEO -> VIDEOS
                DownloadCategory.AUDIO -> MUSIC
                DownloadCategory.IMAGE -> IMAGES
                DownloadCategory.DOCUMENT -> DOCUMENTS
                else -> OTHER
            }
        }
    }
}

/** The index is derived from completed records, not a second database or a storage scan. */
internal fun <T> uniqueLibraryOutputs(
    records: Iterable<T>,
    isComplete: (T) -> Boolean,
    output: (T) -> String,
): List<T> {
    val seen = HashSet<String>()
    return records.filter { record ->
        if (!isComplete(record)) return@filter false
        val raw = output(record).trim()
        val scheme = raw.substringBefore(':', "").lowercase(Locale.ROOT)
        (scheme == "file" || scheme == "content") && raw.substringAfter(':').isNotBlank() &&
            seen.add(scheme + ":" + raw.substringAfter(':'))
    }
}

/** Keep filter labels compact; never infer a format from a long suffix or an empty stem. */
internal fun normalizedLibraryExtension(name: String): String {
    val leaf = name.trim()
    val separator = leaf.lastIndexOf('.')
    if (separator <= 0) return ""
    val extension = leaf.substring(separator + 1).lowercase(Locale.ROOT)
    return extension.takeIf { it.length in 1..12 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }.orEmpty()
}


internal data class FileLibraryStorageSummary(val totalBytes: Long, val usedBytes: Long) {
    val usedFraction: Float get() = (usedBytes.toDouble() / totalBytes.toDouble()).toFloat()
}

internal fun fileLibraryStorageSummary(totalBytes: Long, availableBytes: Long): FileLibraryStorageSummary? {
    if (totalBytes <= 0 || availableBytes !in 0..totalBytes) return null
    return FileLibraryStorageSummary(totalBytes, totalBytes - availableBytes)
}
