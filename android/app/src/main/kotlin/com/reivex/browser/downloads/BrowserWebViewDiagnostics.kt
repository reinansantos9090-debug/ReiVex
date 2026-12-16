package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Capability-only facts. This snapshot never reads a WebView, page, cookie, or browsing store. */
internal data class BrowserWebViewDiagnosticsSnapshot(
    val webViewRelease: String,
    val androidApi: Int,
    val namedProfileIsolation: Boolean,
    val completeProfileDeletion: Boolean,
    val privateFirstPartyCookies: Boolean,
    val privateThirdPartyCookies: Boolean = false,
    val normalThirdPartyCookies: Boolean = true,
    val httpsFirstInNormal: String = "Configurável; depende da preferência do perfil",
    val privateNavigationPolicy: String = "HTTPS preferido; HTTP com aviso e confirmação quando aplicável",
    val nativeFullscreen: Boolean = true,
    val mediaMessageListener: Boolean = false,
    val documentStartScript: Boolean = false,
) {
    val smartMediaCapture: Boolean get() = mediaMessageListener && documentStartScript
    companion object {
        /** Call on the UI thread, as with the other WebView startup and feature checks. */
        fun collect(context: Context): BrowserWebViewDiagnosticsSnapshot {
            val api = Build.VERSION.SDK_INT
            val release = runCatching {
                WebViewCompat.getCurrentWebViewPackage(context.applicationContext)?.versionName
            }.getOrNull()?.takeIf(String::isNotBlank) ?: "Indisponível"
            val profiles = supportsPrivateBrowser()
            // PrivateBrowserScreen uses DELETE_BROWSING_DATA before deleting the temporary profile.
            val purge = profiles && featureSupported(WebViewFeature.DELETE_BROWSING_DATA)
            val messageListener = featureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
            val documentStart = featureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            return fromCapabilities(release, api, profiles, purge, messageListener, documentStart)
        }

        internal fun fromCapabilities(
            webViewRelease: String,
            androidApi: Int,
            namedProfileIsolation: Boolean,
            completePurge: Boolean,
            mediaMessageListener: Boolean = false,
            documentStartScript: Boolean = false,
        ) = BrowserWebViewDiagnosticsSnapshot(
            webViewRelease = webViewRelease,
            androidApi = androidApi,
            namedProfileIsolation = androidApi >= 28 && namedProfileIsolation,
            completeProfileDeletion = androidApi >= 28 && namedProfileIsolation && completePurge,
            // This mirrors PrivateBrowserDataPolicy.allowFirstPartyCookies(...): it only
            // enables cookies in a UUID temporary profile when complete purge is supported.
            privateFirstPartyCookies = androidApi >= 28 && namedProfileIsolation && completePurge,
            mediaMessageListener = mediaMessageListener,
            documentStartScript = documentStartScript,
        )

        private fun featureSupported(feature: String): Boolean =
            runCatching { WebViewFeature.isFeatureSupported(feature) }.getOrDefault(false)
    }
}

/** Read-only, local UI for runtime capabilities; never include page-specific state here. */
@Composable
internal fun BrowserWebViewDiagnosticsDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val snapshot = remember(context) { BrowserWebViewDiagnosticsSnapshot.collect(context) }
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Compatibilidade do WebView") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text("Mostra o que o aparelho suporta. Não analisa sites nem garante que um site específico abrirá.")
                DiagnosticLine("Android", "API ${snapshot.androidApi}")
                DiagnosticLine("WebView instalado", snapshot.webViewRelease)
                DiagnosticLine("Captura inteligente de mídia", supported(snapshot.smartMediaCapture))
                DiagnosticLine("Canal de mensagens do WebView", supported(snapshot.mediaMessageListener))
                DiagnosticLine("Script no início da página", supported(snapshot.documentStartScript))
                DiagnosticLine("Isolamento de perfis", supported(snapshot.namedProfileIsolation))
                DiagnosticLine("Limpeza completa dos dados do perfil", supported(snapshot.completeProfileDeletion))
                DiagnosticLine("Cookies do próprio site no privado",
                    if (snapshot.privateFirstPartyCookies) "Com perfil isolado e limpeza disponível" else "Bloqueados")
                DiagnosticLine("Cookies de terceiros no privado", if (snapshot.privateThirdPartyCookies) "Permitidos" else "Bloqueados")
                DiagnosticLine("Cookies de terceiros no navegador normal", if (snapshot.normalThirdPartyCookies) "Permitidos" else "Bloqueados")
                DiagnosticLine("HTTPS prioritário no normal", snapshot.httpsFirstInNormal)
                DiagnosticLine("Navegação privada", snapshot.privateNavigationPolicy)
                DiagnosticLine("Controle de tela cheia", if (snapshot.nativeFullscreen) "Integrado no ReiVex" else "Indisponível")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
    Text("$label: $value", modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
}

private fun supported(value: Boolean) = if (value) "Disponível" else "Indisponível"
