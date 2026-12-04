package com.reivex.browser.downloads

/** Accessible toolbar summary for the options already found on the current page. */
internal object BrowserDiscoveryBadge {
    fun text(optionCount: Int): String? = when {
        optionCount <= 0 -> null
        optionCount > 99 -> "99+"
        else -> optionCount.toString()
    }

    fun description(isHome: Boolean, optionCount: Int): String = when {
        isHome -> "Downloads"
        optionCount == 1 -> "Revisar 1 opção de download encontrada"
        optionCount > 1 -> "Revisar $optionCount opções de download encontradas"
        else -> "Encontrar opções de download na página"
    }
}
