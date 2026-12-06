package com.reivex.browser.settings

import java.text.Normalizer
import java.util.Locale

internal fun settingsLookupMatches(query: String, keywords: String): Boolean {
    fun normalized(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    val words = normalized(query).trim().split(Regex("\\s+")).filter(String::isNotBlank)
    if (words.isEmpty()) return false
    val target = normalized(keywords)
    return words.all(target::contains)
}
