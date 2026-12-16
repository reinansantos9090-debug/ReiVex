package com.reivex.browser.downloads

internal enum class BrowserFileFilter(val label: String) {
    ALL("Todos"), VIDEO("Vídeos"), AUDIO("Áudios"), IMAGE("Imagens"),
    APP("Aplicativos"), DOCUMENT("Documentos"), ARCHIVE("Compactados"), FILE("Outros");

    fun accepts(format: String): Boolean = when (this) {
        ALL -> true
        VIDEO -> format == "video" || format == "hls" || format == "dash"
        AUDIO -> format == "audio"
        IMAGE -> format == "image"
        APP -> format == "app"
        DOCUMENT -> format == "document"
        ARCHIVE -> format == "archive"
        FILE -> format == "file"
    }
}
