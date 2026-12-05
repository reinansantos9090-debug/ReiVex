package com.reivex.browser.settings

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.reivex.browser.profiles.BrowserProfileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.IDN
import java.net.URI
import java.util.Locale
import kotlin.coroutines.resume

internal enum class BrowserDataControl(val label: String, val effect: String) {
    COOKIES("Cookies do navegador normal", "Você pode sair das contas nos sites. Não altera a conta GitHub do ReiVex."),
    SITES("Armazenamento dos sites", "Remove os dados locais de sites do armazenamento padrão do WebView."),
    SITE_DOMAIN(
        "Dados de um site",
        "Remove dados do domínio do site no perfil selecionado, incluindo cookies, cache, armazenamento local e service workers. O WebView pode incluir subdomínios e conteúdo incorporado.",
    ),
    CACHE("Cache do Android WebView", "Removerá arquivos em cache das páginas neste app. Não apaga downloads nem favoritos."),
}

internal class BrowserDataUnsupportedException(message: String) : IllegalStateException(message)

internal fun normalizeSiteForDeletion(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.length !in 4..2048 || trimmed.any(Char::isISOControl)) return null
    val candidate = if (SCHEME_PREFIX.containsMatchIn(trimmed)) trimmed else "https://$trimmed"
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true) && !uri.scheme.equals("https", ignoreCase = true)) return null
    val authority = uri.rawAuthority ?: return null
    if ('@' in authority) return null
    val rawHost = uri.host ?: when {
        authority.count { it == ':' } == 1 && authority.substringAfterLast(':').all(Char::isDigit) ->
            authority.substringBeforeLast(':')
        ':' !in authority -> authority
        else -> return null
    }
    val host = rawHost.trimEnd('.').takeIf(String::isNotBlank) ?: return null
    val ascii = runCatching { IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES) }
        .getOrNull()?.lowercase(Locale.ROOT) ?: return null
    val labels = ascii.split('.')
    if (ascii.length > 253 || labels.size < 2 || labels.any { it.isEmpty() || it.length > 63 }) return null
    return ascii
}

internal fun siteDeletionConfirmation(site: String, profileLabel: String): String =
    "Endereço: $site\nPerfil: $profileLabel\n\nO Android WebView remove os dados do domínio registrável correspondente, o que pode incluir subdomínios e conteúdo incorporado. A limpeza pode remover cookies, cache, armazenamento local e service workers desse domínio. Confira o endereço e o perfil antes de continuar."

internal suspend fun clearBrowserData(context: Context, control: BrowserDataControl): String =
    withContext(Dispatchers.Main.immediate) {
        when (control) {
            BrowserDataControl.COOKIES -> {
                val cookies = CookieManager.getInstance()
                val removed = suspendCancellableCoroutine { continuation ->
                    cookies.removeAllCookies { result -> if (continuation.isActive) continuation.resume(result == true) }
                }
                withContext(Dispatchers.IO) { cookies.flush() }
                if (removed) "Cookies removidos." else "Não havia cookies para remover."
            }
            BrowserDataControl.SITES -> {
                WebStorage.getInstance().deleteAllData()
                "Limpeza dos dados de sites solicitada ao Android WebView."
            }
            BrowserDataControl.SITE_DOMAIN -> throw IllegalArgumentException(
                "Informe o site e confirme o perfil antes de limpar os dados.",
            )
            BrowserDataControl.CACHE -> {
                val view = WebView(context)
                try { view.clearCache(true) } finally { view.destroy() }
                "Limpeza do cache solicitada ao Android WebView."
            }
        }
    }

internal suspend fun clearSelectedSiteData(
    context: Context,
    siteInput: String,
    expectedProfileId: String,
): String = withContext(Dispatchers.Main.immediate) {
    val site = normalizeSiteForDeletion(siteInput)
        ?: throw IllegalArgumentException("Informe um domínio ou endereço HTTP ou HTTPS válido.")
    val repository = BrowserProfileRepository(context.applicationContext)
    val selected = repository.selectedProfileOrNull()
        ?: throw IllegalStateException("Não foi possível identificar o perfil selecionado. Selecione um perfil e tente novamente.")
    if (selected.id != expectedProfileId) {
        throw IllegalStateException("O perfil selecionado mudou. Abra a limpeza novamente para conferir o perfil e confirmar.")
    }
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
        throw BrowserDataUnsupportedException(
            "Este Android System WebView não oferece a limpeza de dados por site. Atualize o WebView para usar esse recurso.",
        )
    }

    val storage = if (selected.isDefault) {
        WebStorage.getInstance()
    } else {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            throw BrowserDataUnsupportedException(
                "Este Android System WebView não oferece perfis separados; os dados do perfil selecionado não foram alterados.",
            )
        }
        val name = selected.webViewName
            ?: throw IllegalStateException("Não foi possível identificar o armazenamento deste perfil.")
        val profile = ProfileStore.getInstance().getOrCreateProfile(name)
        check(profile.name == name) { "WebView returned a different profile." }
        profile.webStorage
    }

    suspendCancellableCoroutine<Unit> { continuation ->
        WebStorageCompat.deleteBrowsingDataForSite(storage, site, Runnable {
            if (continuation.isActive) continuation.resume(Unit)
        })
    }
    "Limpeza dos dados desse site concluída no perfil ${selected.label}."
}

private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
