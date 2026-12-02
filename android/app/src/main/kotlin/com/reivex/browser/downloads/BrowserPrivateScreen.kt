package com.reivex.browser.downloads

import android.annotation.SuppressLint
import android.os.Build
import android.app.Activity
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID

/** Accessed on the WebView/UI thread only. Never opens a named profile through ProfileStore. */
private object PrivateProfiles {
    private const val prefix = "reivex-private-"
    private val active = mutableSetOf<String>()
    fun start(): String {
        val store = ProfileStore.getInstance()
        store.allProfileNames.filter { it.startsWith(prefix) && it !in active }
            .forEach { runCatching { store.deleteProfile(it) } }
        return (prefix + UUID.randomUUID()).also { active.add(it) }
    }

    fun release(name: String) {
        active.remove(name)
        runCatching { ProfileStore.getInstance().deleteProfile(name) }
        // A provider that fails deletion will be retried on the next session start.
        // Profiles are unique and obsolete profiles are never reopened.
    }
}

internal fun supportsPrivateBrowser(): Boolean = Build.VERSION.SDK_INT >= 28 &&
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BrowserPrivateScreen(engine: BrowserSearchEngine, onClose: () -> Unit) {
    val context = LocalContext.current
    var address by remember { mutableStateOf("") } // Deliberately not rememberSaveable.
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var rendererGone by remember { mutableStateOf(false) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    val privateView = remember {
        if (!supportsPrivateBrowser()) null else runCatching {
            val name = PrivateProfiles.start()
            var view: WebView? = null
            try {
                val browser = WebView(context).also { view = it }
                WebViewCompat.setProfile(browser, name)
                val profile = WebViewCompat.getProfile(browser)
                check(profile.name == name)
                profile.cookieManager.setAcceptCookie(false)
                profile.cookieManager.setAcceptThirdPartyCookies(browser, false)
                check(!profile.cookieManager.acceptCookie())
                browser.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                browser.settings.apply {
                    javaScriptEnabled = false
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    safeBrowsingEnabled = true
                }
                browser.webChromeClient = WebChromeClient()
                browser.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        BrowserPrivacyPolicy.secureOrigin(request.url.toString()) == null
                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        canBack = view.canGoBack()
                        canForward = view.canGoForward()
                    }
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        message = ""
                        loading = true
                        if (BrowserPrivacyPolicy.secureOrigin(url) != null) address = url.take(4096)
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        loading = false
                    }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            loading = false
                            message = "Não foi possível carregar esta página."
                        }
                    }
                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                        handler.cancel()
                        loading = false
                        message = "Conexão recusada: certificado inválido."
                    }
                    override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                        handler.cancel()
                        loading = false
                        message = "A autenticação não está disponível nesta sessão privada."
                    }
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        rendererGone = true
                        loading = false
                        return true
                    }
                }
                browser.setDownloadListener { _, _, _, _, _ ->
                    loading = false
                    message = "Downloads não são encaminhados pela sessão privada. Use uma guia normal se quiser baixar."
                }
                name to browser
            } catch (e: RuntimeException) {
                view?.destroy()
                PrivateProfiles.release(name)
                throw e
            }
        }.getOrNull()
    }

    DisposableEffect(privateView) {
        val window = (context as? Activity)?.window
        val viewedOnSecureWindow = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (window != null && !viewedOnSecureWindow) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (window != null && !viewedOnSecureWindow) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            privateView?.let { (name, view) ->
                (view.parent as? ViewGroup)?.removeView(view)
                if (!rendererGone) view.stopLoading()
                view.destroy()
                PrivateProfiles.release(name)
            }
        }
    }
    val browser = privateView?.second?.takeUnless { rendererGone }
    fun submit() {
        val url = BrowserPrivacyPolicy.privateAddress(address, engine)
        if (url != null && browser != null) {
            message = ""
            browser.loadUrl(url)
        } else message = "Digite um endereço HTTPS válido ou um termo de pesquisa."
    }
    BackHandler {
        if (browser != null && browser.canGoBack()) browser.goBack() else onClose()
    }

    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Sessão privada", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text("Encerrar") }
            }
            Text(
                "Não usa os logins nem grava histórico do ReiVex. Cookies e JavaScript ficam desligados: alguns sites não funcionam. Sites e redes ainda podem identificar sua visita.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
            )
            if (browser != null) {
                OutlinedTextField(
                    value = address, onValueChange = { address = it.take(4096) },
                    label = { Text("Endereço HTTPS ou pesquisa") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { browser.goBack() }, enabled = canBack) { Text("Voltar") }
                    TextButton(onClick = { browser.goForward() }, enabled = canForward) { Text("Avançar") }
                    TextButton(onClick = { if (loading) { browser.stopLoading(); loading = false } else browser.reload() }) {
                        Text(if (loading) "Parar" else "Atualizar")
                    }
                    TextButton(onClick = { submit() }) { Text("Ir") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotBlank()) Text(message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                AndroidView(factory = { browser }, modifier = Modifier.fillMaxWidth().weight(1f))
            } else Text(
                if (rendererGone) "O navegador foi interrompido. Encerre a sessão para começar outra."
                else "Não foi possível criar um perfil separado neste dispositivo. O navegador normal não foi usado.",
                Modifier.padding(16.dp),
            )
        }
    }
}
