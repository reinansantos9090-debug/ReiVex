package com.reivex.browser.downloads

internal enum class BrowserFileFilter(val label: String) {
    ALL("Todos"), VIDEO("Vídeos"), AUDIO("Áudios"), FILE("Arquivos");

    fun accepts(format: String): Boolean = when (this) {
        ALL -> true
        VIDEO -> format == "video" || format == "hls" || format == "dash"
        AUDIO -> format == "audio"
        FILE -> format == "file"
    }
}
