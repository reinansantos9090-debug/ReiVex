package com.reivex.browser.downloads

import java.net.URI

internal object BrowserHttpsFirstPolicy {
    sealed interface Decision {
        data class UpgradeToHttps(val url: String) : Decision
        data class ConfirmHttpRedirect(val url: String) : Decision
        data object PassThrough : Decision
    }

    /**
     * Trata apenas GET de quadro principal. Só um redirect HTTP explicitamente
     * sinalizado pelo WebView gera uma confirmação. A origem da página não é
     * inferida de view.url.
     */
    fun forWebViewRequest(
        url: String,
        method: String,
        isMainFrame: Boolean,
        isRedirect: Boolean,
        enabled: Boolean,
        privateMode: Boolean,
    ): Decision {
        if (!enabled || privateMode || !isMainFrame ||
            !method.equals("GET", ignoreCase = true)
        ) return Decision.PassThrough

        val http = parseWebUrl(url, "http") ?: return Decision.PassThrough
        return if (isRedirect) {
            Decision.ConfirmHttpRedirect(http.toASCIIString())
        } else {
            upgrade(http)?.let(Decision::UpgradeToHttps) ?: Decision.PassThrough
        }
    }

    /** Para chamadas explícitas do app a loadUrl; não cria confirmação. */
    fun forAppLoad(url: String, enabled: Boolean, privateMode: Boolean): String {
        if (!enabled || privateMode) return url
        val http = parseWebUrl(url, "http") ?: return url
        return upgrade(http) ?: url
    }

    internal fun isValidHttpUrl(value: String): Boolean =
        parseWebUrl(value, "http") != null

    private fun parseWebUrl(value: String, scheme: String): URI? =
        runCatching { URI(value) }
            .getOrNull()
            ?.takeIf { uri ->
                !uri.isOpaque &&
                    uri.scheme.equals(scheme, ignoreCase = true) &&
                    uri.rawUserInfo == null &&
                    !uri.host.isNullOrBlank() &&
                    (uri.port == -1 || uri.port in 1..65535)
            }

    private fun upgrade(uri: URI): String? {
        val authority = uri.rawAuthority ?: return null
        val upgradedAuthority =
            if (uri.port == 80) authority.removeSuffix(":80") else authority

        // Preserva os componentes crus, inclusive percent-encoding, query e fragmento.
        return buildString {
            append("https://")
            append(upgradedAuthority)
            uri.rawPath?.let(::append)
            uri.rawQuery?.let { append('?'); append(it) }
            uri.rawFragment?.let { append('#'); append(it) }
        }
    }
}
