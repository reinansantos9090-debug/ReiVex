package com.reivex.browser.settings

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal enum class BrowserDataControl(val label: String, val effect: String) {
    COOKIES(
        "Cookies do perfil selecionado",
        "Você pode sair das contas nos sites abertos neste perfil.",
    ),
    SITES(
        "Armazenamento dos sites do perfil selecionado",
        "Dados locais de sites neste perfil do Android WebView podem ser apagados. Remova os cookies separadamente se quiser sair das contas.",
    ),
    CACHE(
        "Cache do Android WebView (todos os perfis)",
        "Limpa o cache de páginas do Android WebView deste app em todos os perfis. Não apaga downloads nem favoritos.",
    ),
}

/** Resolve an explicitly captured profile ID; never re-reads the app's current selection. */
internal fun browserDataProfileName(repository: BrowserProfileRepository, profileId: String): String? {
    if (profileId == DEFAULT_BROWSER_PROFILE_ID) return null
    return repository.profile(profileId)?.webViewName
        ?: throw IllegalStateException("O perfil selecionado não está mais disponível.")
}

internal fun <T : Any> requireSupportedExistingBrowserProfile(
    profileName: String,
    supported: Boolean,
    lookup: (String) -> T?,
): T {
    if (!supported) throw IllegalStateException("Perfis separados não são compatíveis neste Android WebView.")
    return lookup(profileName)
        ?: throw IllegalStateException("O perfil selecionado não está mais disponível.")
}

private data class BrowserDataStores(
    val cookies: CookieManager,
    val webStorage: WebStorage,
)

private fun browserDataStores(context: Context, profileId: String): BrowserDataStores {
    val repository = BrowserProfileRepository(context)
    val profileName = browserDataProfileName(repository, profileId)
    if (profileName == null) {
        return BrowserDataStores(CookieManager.getInstance(), WebStorage.getInstance())
    }

    val profile = requireSupportedExistingBrowserProfile(
        profileName = profileName,
        supported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
        lookup = { name -> ProfileStore.getInstance().getProfile(name) },
    )
    return BrowserDataStores(profile.cookieManager, profile.webStorage)
}

/** profileId is captured when the confirmation dialog opens; null is reserved for app-wide cache clearing. */
internal suspend fun clearBrowserData(
    context: Context,
    control: BrowserDataControl,
    profileId: String?,
): String = withContext(Dispatchers.Main.immediate) {
    when (control) {
        BrowserDataControl.COOKIES -> {
            val selectedId = requireNotNull(profileId) { "A limpeza de cookies exige um perfil explícito." }
            val cookies = browserDataStores(context, selectedId).cookies
            val removed = suspendCancellableCoroutine { continuation ->
                cookies.removeAllCookies { result -> if (continuation.isActive) continuation.resume(result == true) }
            }
            withContext(Dispatchers.IO) { cookies.flush() }
            if (removed) "Cookies removidos." else "Não havia cookies para remover."
        }
        BrowserDataControl.SITES -> {
            val selectedId = requireNotNull(profileId) { "A limpeza de dados de sites exige um perfil explícito." }
            browserDataStores(context, selectedId).webStorage.deleteAllData()
            "Limpeza dos dados de sites solicitada ao Android WebView."
        }
        BrowserDataControl.CACHE -> {
            val view = WebView(context)
            try { view.clearCache(true) } finally { view.destroy() }
            "Limpeza do cache de todos os perfis solicitada ao Android WebView."
        }
    }
}
