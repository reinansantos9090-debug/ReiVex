package com.reivex.browser.downloads

import android.annotation.SuppressLint
import android.os.Build
import android.view.Window
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import kotlinx.coroutines.delay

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

    fun release(name: String, storage: WebStorage? = null) {
        if (storage != null) runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA))
                WebStorageCompat.deleteBrowsingData(storage) {}
            else storage.deleteAllData()
        }.onFailure { runCatching { storage.deleteAllData() } }
        active.remove(name)
        runCatching { ProfileStore.getInstance().deleteProfile(name) }
        // A provider that fails deletion will be retried on the next session start.
        // Profiles are unique and obsolete profiles are never reopened.
    }
}

private class PrivateWebSession(val name: String, val view: WebView, private val storage: WebStorage) {
    private var closed = false
    fun close(rendererGone: Boolean = false) {
        if (closed) return
        closed = true
        (view.parent as? ViewGroup)?.removeView(view)
        if (!rendererGone) runCatching { view.stopLoading() }
        try { view.destroy() } finally { PrivateProfiles.release(name, storage) }
    }
}

internal fun supportsPrivateBrowser(): Boolean = Build.VERSION.SDK_INT >= 28 &&
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BrowserPrivateScreen(engine: BrowserSearchEngine, window: Window, onClose: () -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val addressFocus = remember { FocusRequester() }
    val providerSupported = remember { supportsPrivateBrowser() }
    var attempt by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf("") } // Deliberately not rememberSaveable.
    var message by remember { mutableStateOf("") }
    var addressError by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var pageVisible by remember { mutableStateOf(false) }
    var submission by remember { mutableIntStateOf(0) }
    var rendererGone by remember { mutableStateOf(false) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val wasSecure = window.attributes.flags and flag != 0
        if (!wasSecure) window.addFlags(flag)
        onDispose { if (!wasSecure) window.clearFlags(flag) }
    }
    var privateView by remember(attempt) { mutableStateOf<PrivateWebSession?>(null) }
    var initializing by remember(attempt) { mutableStateOf(true) }
    DisposableEffect(attempt, providerSupported, context) {
        val sessionForEffect = if (!providerSupported) null else runCatching {
            val name = PrivateProfiles.start()
            var view: WebView? = null
            var storage: WebStorage? = null
            var session: PrivateWebSession? = null
            try {
                val browser = WebView(context).also { view = it }
                WebViewCompat.setProfile(browser, name)
                val profile = WebViewCompat.getProfile(browser)
                check(profile.name == name)
                val profileStorage = profile.webStorage.also { storage = it }
                profile.cookieManager.setAcceptCookie(false)
                profile.cookieManager.setAcceptThirdPartyCookies(browser, false)
                check(!profile.cookieManager.acceptCookie())
                val created = PrivateWebSession(name, browser, profileStorage)
                session = created
                browser.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                browser.settings.apply {
                    // Activated only after WebView confirmed the separate profile.
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    safeBrowsingEnabled = true
                }
                browser.webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
                    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                        callback.invoke(origin, false, false)
                    }
                }
                browser.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val blocked = BrowserPrivacyPolicy.secureOrigin(request.url.toString()) == null
                        if (blocked && request.isForMainFrame) {
                            loading = false
                            message = "A sessão privada só abre páginas HTTPS."
                        }
                        return blocked
                    }
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (request.url.scheme.equals("http", true))
                            WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                                java.io.ByteArrayInputStream(byteArrayOf()))
                        else null
                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        canBack = view.canGoBack()
                        canForward = view.canGoForward()
                    }
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        if (BrowserPrivacyPolicy.secureOrigin(url) == null) {
                            view.stopLoading()
                            loading = false
                            message = "A sessão privada só abre páginas HTTPS."
                            return
                        }
                        message = ""
                        loading = true
                        address = url.take(4096)
                    }
                    override fun onPageCommitVisible(view: WebView, url: String) {
                        if (message.isBlank() && BrowserPrivacyPolicy.secureOrigin(url) != null) {
                            if (!pageVisible) loading = false
                            pageVisible = true
                        }
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        // onPageFinished is not a paint signal. Keep the first-load placeholder
                        // until a page actually commits or the deadline expires.
                        if (pageVisible) loading = false
                    }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            loading = false
                            message = "Não foi possível carregar esta página."
                        }
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) {
                            loading = false
                            message = if (request.url.scheme.equals("http", true)) "A sessão privada só abre páginas HTTPS."
                                else "O site respondeu com HTTP " + response.statusCode + ". Alguns sites exigem cookies."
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
                        runCatching { created.close(rendererGone = true) }
                        return true
                    }
                }
                browser.setDownloadListener { _, _, _, _, _ ->
                    loading = false
                    message = "Downloads não são encaminhados pela sessão privada. Use uma guia normal se quiser baixar."
                }
                created
            } catch (e: RuntimeException) {
                val initialized = session
                if (initialized != null) runCatching { initialized.close() }
                else try { view?.destroy() } finally { PrivateProfiles.release(name, storage) }
                throw e
            }
        }.getOrNull()
        privateView = sessionForEffect
        initializing = false
        onDispose { runCatching { sessionForEffect?.close() } }
    }
    val browser = privateView?.view?.takeUnless { rendererGone }
    LaunchedEffect(browser, submission, pageVisible, loading) {
        if (browser != null && loading && !pageVisible) {
            delay(20_000L)
            if (!rendererGone && loading && !pageVisible) {
                loading = false
                message = "A página demorou para responder. Confira sua conexão e tente novamente."
                browser.stopLoading()
            }
        }
    }
    fun submit() {
        val url = BrowserPrivacyPolicy.privateAddress(address, engine)
        if (url != null && browser != null) {
            focusManager.clearFocus()
            message = ""
            addressError = false
            loading = true
            submission++
            browser.loadUrl(url)
        } else addressError = true
    }
    BackHandler {
        if (browser != null && browser.canGoBack()) browser.goBack() else onClose()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            VexScreenHeader(title = "Sessão privada") {
                TextButton(onClick = onClose) { Text("Encerrar") }
            }
            if (browser != null) {
                OutlinedTextField(
                    value = address, onValueChange = {
                        address = it.take(4096)
                        addressError = false
                    },
                    label = { Text("Endereço HTTPS ou pesquisa") }, singleLine = true,
                    isError = addressError,
                    supportingText = if (addressError) {
                        { Text("Digite um endereço HTTPS válido ou um termo de pesquisa.") }
                    } else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(addressFocus),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { browser.goBack() }, enabled = canBack) { Text("Voltar") }
                    TextButton(onClick = { browser.goForward() }, enabled = canForward) { Text("Avançar") }
                    TextButton(enabled = loading || submission > 0, onClick = {
                        if (loading) {
                            loading = false
                            message = if (pageVisible) "" else "Carregamento interrompido."
                            browser.stopLoading()
                        } else if (!pageVisible) {
                            submit()
                        } else {
                            message = ""
                            loading = true
                            browser.reload()
                        }
                    }) {
                        Text(if (loading) "Parar" else "Atualizar")
                    }
                    TextButton(onClick = { submit() }) { Text("Ir") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (pageVisible && message.isNotBlank()) {
                    Text(message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    // Attach before loading; keep the WebView for navigation history and show only
                    // real page content once Chromium confirms the main frame can be drawn.
                    AndroidView(factory = { browser }, modifier = Modifier.matchParentSize()
                        .alpha(if (pageVisible) 1f else 0f),
                        update = { it.importantForAccessibility = if (pageVisible)
                            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS })
                    if (!pageVisible) PrivateBrowserPlaceholder(
                        title = when {
                            loading -> "Carregando página"
                            message.isNotBlank() -> "Página não aberta"
                            else -> "Navegação privada"
                        },
                        detail = when {
                            loading -> "A página aparecerá aqui assim que estiver pronta."
                            message.isNotBlank() -> message
                            else -> "Digite um endereço HTTPS ou pesquise com ${engine.label}. Nenhum site é aberto automaticamente."
                        },
                        action = when {
                            loading -> null
                            submission > 0 -> "Tentar novamente"
                            else -> "Digitar endereço"
                        },
                        onAction = { if (submission > 0) submit() else addressFocus.requestFocus() },
                        showPrivacy = true,
                    )
                }
            } else Box(Modifier.fillMaxWidth().weight(1f)) {
                PrivateBrowserPlaceholder(
                    title = if (initializing) "Abrindo sessão privada" else "Sessão privada indisponível",
                    detail = when {
                        initializing -> "Preparando um perfil separado."
                        !providerSupported -> "O WebView não oferece perfis separados. Atualize o Android System WebView e tente novamente."
                        rendererGone -> "O navegador foi interrompido. Abra uma nova sessão para continuar."
                        else -> "Não foi possível criar um perfil separado. A guia normal não foi usada."
                    },
                    action = if (providerSupported && !initializing) "Tentar em nova sessão" else null,
                    onAction = {
                        rendererGone = false; address = ""; message = ""; loading = false
                        addressError = false; pageVisible = false; submission = 0
                        canBack = false; canForward = false; attempt++
                    },
                )
            }
        }
    }
}

@Composable
private fun PrivateBrowserPlaceholder(
    title: String,
    detail: String,
    action: String?,
    onAction: () -> Unit,
    showPrivacy: Boolean = false,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(detail, style = MaterialTheme.typography.bodyLarge)
            if (action != null) TextButton(onClick = onAction) { Text(action) }
            if (showPrivacy) Text(
                "O ReiVex não grava histórico nem usa os logins das guias normais. Cookies ficam desligados. Sites e redes ainda podem identificar sua visita.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
