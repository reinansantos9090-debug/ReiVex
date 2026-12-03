package com.reivex.browser.settings

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

internal enum class BrowserDataControl(val label: String, val effect: String) {
    COOKIES("Cookies do navegador normal", "Você pode sair das contas nos sites. Não altera a conta GitHub do ReiVex."),
    SITES("Armazenamento dos sites", "Dados locais de sites no Android WebView podem ser apagados. Remova cookies separadamente se quiser sair das contas."),
    CACHE("Cache do Android WebView", "Removerá arquivos em cache das páginas neste app. Não apaga downloads nem favoritos."),
}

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
            BrowserDataControl.CACHE -> {
                val view = WebView(context)
                try { view.clearCache(true) } finally { view.destroy() }
                "Limpeza do cache solicitada ao Android WebView."
            }
        }
    }
