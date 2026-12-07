package com.reivex.browser.downloads
import com.reivex.browser.diagnostics.DiagnosticEvent
import com.reivex.browser.diagnostics.BrowserWebTrace
import com.reivex.browser.diagnostics.ReiVexDiagnostics

import com.reivex.browser.ui.theme.ReiVexPreservedBrowserNavigationChrome
import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Window
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.UUID
import kotlinx.coroutines.delay

/** All operations are on the WebView/UI thread. Private profiles are never reopened. */
private object PrivateProfiles {
    private val active = mutableSetOf<String>()
    private val deleting = mutableSetOf<String>()
    private val main = Handler(Looper.getMainLooper())

    fun sweepOrphans() {
        val store = ProfileStore.getInstance()
        store.allProfileNames.filter { PrivateBrowserDataPolicy.isTemporaryProfile(it) && it !in active && it !in deleting }
            .forEach { runCatching { store.deleteProfile(it) } }
    }

    fun start(): String {
        sweepOrphans()
        return ("${PrivateBrowserDataPolicy.PROFILE_PREFIX}${UUID.randomUUID()}").also { active.add(it) }
    }

    fun release(name: String, storage: WebStorage?, cookies: CookieManager?) {
        if (!PrivateBrowserDataPolicy.isTemporaryProfile(name) || !active.remove(name)) return
        deleting.add(name)
        // Prevent the old WebView's cookie manager from accepting a late reply.
        runCatching { cookies?.setAcceptCookie(false) }
        val finish = Runnable {
            if (deleting.remove(name)) runCatching { ProfileStore.getInstance().deleteProfile(name) }
        }
        if (storage != null && WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            // This includes cookies, network cache and JavaScript-readable storage. Delete
            // the profile after the purge; also retry profile removal if a provider stalls.
            main.postDelayed(finish, 5_000L)
            val started = runCatching {
                WebStorageCompat.deleteBrowsingData(storage) { main.removeCallbacks(finish); finish.run() }
            }.isSuccess
            if (started) return
            main.removeCallbacks(finish)
        }
        runCatching { cookies?.removeAllCookies(null) }
        runCatching { storage?.deleteAllData() }
        finish.run()
        // If provider deletion fails or Android kills the process during cleanup,
        // the next app/browser start sweeps any orphan without ever opening it.
    }
}

internal fun sweepAbandonedPrivateProfiles() {
    if (supportsPrivateBrowser()) runCatching { PrivateProfiles.sweepOrphans() }
}

private class PrivateWebSession(
    val name: String,
    val view: WebView,
    private val storage: WebStorage,
    private val cookies: CookieManager,
    private val trace: BrowserWebTrace,
) {
    private var closed = false
    fun close(rendererGone: Boolean = false) {
        if (closed) return
        closed = true
        (view.parent as? ViewGroup)?.removeView(view)
        if (!rendererGone) runCatching { view.stopLoading() }
        trace.record(DiagnosticEvent.WEBVIEW_RELEASE_BEGIN, 4)
        try {
            view.destroy()
            trace.record(DiagnosticEvent.WEBVIEW_DESTROYED, 4)
        } finally { PrivateProfiles.release(name, storage, cookies) }
    }
}

internal fun supportsPrivateBrowser(): Boolean = Build.VERSION.SDK_INT >= 28 &&
    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

private data class PrivateHttpPrompt(val url: String, val allowHttpsChoice: Boolean)

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BrowserPrivateScreen(
    engine: BrowserSearchEngine,
    window: Window,
    activity: Activity,
    onOpenDownloads: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
    val providerSupported = remember { supportsPrivateBrowser() }
    val completePurgeSupported = remember(providerSupported) {
        providerSupported && WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)
    }
    val fullscreen = remember(activity) { BrowserFullscreen(activity) }
    var attempt by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf("") } // Deliberately not rememberSaveable.
    var message by remember { mutableStateOf("") }
    var addressError by remember { mutableStateOf(false) }
    var home by remember { mutableStateOf(true) }
    var homeSearch by remember { mutableStateOf("") }
    var overview by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var privacyNote by remember { mutableStateOf(false) }
    var showWebViewDiagnostics by remember { mutableStateOf(false) }
    var downloadNote by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var loading by remember { mutableStateOf(false) }
    var navigation by remember(attempt) { mutableStateOf(PrivateBrowserNavigationState()) }
    var allowedHttpOrigin by remember(attempt) { mutableStateOf<String?>(null) }
    var httpPrompt by remember(attempt) { mutableStateOf<PrivateHttpPrompt?>(null) }
    val pageVisible = navigation.hasVisibleDocument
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
            var cookies: CookieManager? = null
            var session: PrivateWebSession? = null
            val trace = BrowserWebTrace()
            try {
                ReiVexDiagnostics.note(DiagnosticEvent.PRIVATE_WEBVIEW_CREATE)
                val browser = WebView(context).also { view = it }
                trace.record(DiagnosticEvent.WEBVIEW_CREATED, 4)
                WebViewCompat.setProfile(browser, name)
                val profile = WebViewCompat.getProfile(browser)
                check(profile.name == name)
                val profileStorage = profile.webStorage.also { storage = it }
                val privateCookies = profile.cookieManager.also { cookies = it }
                val mayUseTemporaryCookies = PrivateBrowserDataPolicy.allowFirstPartyCookies(name, completePurgeSupported)
                privateCookies.setAcceptCookie(mayUseTemporaryCookies)
                privateCookies.setAcceptThirdPartyCookies(browser, false)
                check(privateCookies.acceptCookie() == mayUseTemporaryCookies)
                check(!privateCookies.acceptThirdPartyCookies(browser))
                val created = PrivateWebSession(name, browser, profileStorage, privateCookies, trace)
                session = created
                browser.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                browser.settings.apply {
                    // Activated only after WebView confirmed the separate profile.
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    useWideViewPort = true
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    mediaPlaybackRequiresUserGesture = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = BrowserNavigationUxPolicy.mobileUserAgent(
                        WebSettings.getDefaultUserAgent(context),
                    )
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    safeBrowsingEnabled = true
                }
                browser.webChromeClient = object : WebChromeClient() {
                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                        if (home || navigation.committedUrl == null) callback.onCustomViewHidden()
                        else fullscreen.show(view, callback)
                    }
                    override fun onHideCustomView() { fullscreen.hide() }
                    override fun onProgressChanged(view: WebView, newProgress: Int) {
                        progress = newProgress
                        if (newProgress == 100 && navigation.currentNavigationCommitted) loading = false
                    }
                    override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
                    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                        callback.invoke(origin, false, false)
                    }
                }
                browser.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url.toString()
                        if (PrivateBrowserHttpPolicy.page(url) == null) {
                            if (request.isForMainFrame) {
                                httpPrompt = null
                                navigation = navigation.mainFrameFailed()
                                loading = false
                                message = "A sessão privada só abre páginas HTTP e HTTPS."
                            }
                            return true
                        }
                        if (request.isForMainFrame && BrowserPrivacyPolicy.secureOrigin(url) != null) {
                            allowedHttpOrigin = null
                            httpPrompt = null
                        }
                        if (PrivateBrowserHttpPolicy.needsConfirmation(
                                url, allowedHttpOrigin, request.isForMainFrame, request.method,
                            )) {
                            navigation = navigation.mainFrameFailed()
                            loading = false
                            httpPrompt = PrivateHttpPrompt(url, allowHttpsChoice = !request.isRedirect)
                            return true
                        }
                        return false
                    }
                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        canBack = view.canGoBack()
                        canForward = view.canGoForward()
                    }
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        trace.newDocument()
                        ReiVexDiagnostics.note(DiagnosticEvent.PRIVATE_NAV_START)
                        if (PrivateBrowserHttpPolicy.page(url) == null) {
                            view.stopLoading()
                            navigation = navigation.mainFrameFailed()
                            loading = false
                            message = "A sessão privada só abre páginas HTTP e HTTPS."
                            return
                        }
                        if (PrivateBrowserHttpPolicy.cleartextOrigin(url) != allowedHttpOrigin) allowedHttpOrigin = null
                        httpPrompt = null
                        navigation = navigation.mainFrameStarted()
                        submission++
                        message = ""
                        loading = true
                        progress = 0
                        if (!home) address = url.take(4096)
                    }
                    override fun onPageCommitVisible(view: WebView, url: String) {
                        ReiVexDiagnostics.note(DiagnosticEvent.PRIVATE_NAV_COMMIT)
                        if (loading && view.url == url && PrivateBrowserHttpPolicy.page(url) != null) {
                            navigation = navigation.pageCommitted(url)
                            if (!home) address = url.take(4096)
                            if (progress == 100) loading = false
                        }
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        // onPageFinished is not a paint signal. Keep the first-load placeholder
                        // until a page actually commits or the deadline expires.
                        if (navigation.currentNavigationCommitted && navigation.committedUrl == url) loading = false
                    }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) {
                            navigation = navigation.mainFrameFailed()
                            loading = false
                            message = "Não foi possível carregar esta página."
                        }
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (PrivateBrowserHttpPolicy.shouldReportMainFrameError(
                                request.isForMainFrame, response.statusCode, request.url.toString(),
                            )
                        ) {
                            // An HTTPS server can still send a legitimate sign-in or error document.
                            // Only the WebView commit can make that content visible.
                            message = "O site respondeu com HTTP ${response.statusCode}."
                        }
                    }
                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                        handler.cancel()
                        // Invalid subresources stay blocked but cannot hide a valid main document.
                        if (error.url == address || error.url == view.url) {
                            httpPrompt = null
                            allowedHttpOrigin = null
                            navigation = navigation.mainFrameFailed()
                            loading = false
                            message = "Conexão recusada: certificado inválido."
                        }
                    }
                    override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                        handler.cancel()
                        navigation = navigation.mainFrameFailed()
                        loading = false
                        message = "A autenticação não está disponível nesta sessão privada."
                    }
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        ReiVexDiagnostics.note(DiagnosticEvent.PRIVATE_RENDERER_GONE, if (detail.didCrash()) 1 else 0)
                        fullscreen.hide(notifyWebView = false)
                        rendererGone = true
                        navigation = navigation.mainFrameFailed()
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
                else try {
                    view?.let {
                        trace.record(DiagnosticEvent.WEBVIEW_RELEASE_BEGIN, 4)
                        it.destroy()
                        trace.record(DiagnosticEvent.WEBVIEW_DESTROYED, 4)
                    }
                } finally { PrivateProfiles.release(name, storage, cookies) }
                throw e
            }
        }.getOrNull()
        privateView = sessionForEffect
        initializing = false
        onDispose {
            runCatching { fullscreen.hide() }
            runCatching { sessionForEffect?.close() }
        }
    }
    val browser = privateView?.view?.takeUnless { rendererGone }
    LaunchedEffect(browser, submission, navigation.currentNavigationCommitted, loading) {
        if (browser != null && navigation.shouldRunWatchdog(loading)) {
            delay(20_000L)
            if (!rendererGone && navigation.shouldRunWatchdog(loading)) {
                navigation = navigation.mainFrameFailed()
                loading = false
                if (message.isBlank()) message = "A página demorou para responder. Confira sua conexão e tente novamente."
                browser.stopLoading()
            }
        }
    }
    fun openPage(url: String) {
        val view = browser ?: return
        focusManager.clearFocus()
        home = false
        address = url
        homeSearch = ""
        message = ""
        addressError = false
        navigation = navigation.mainFrameStarted()
        loading = true
        progress = 0
        submission++
        view.loadUrl(url)
    }
    fun submit(input: String) {
        val url = BrowserPrivacyPolicy.privateAddress(input, engine)
        if (url == null || browser == null) {
            addressError = true
            return
        }
        if (PrivateBrowserHttpPolicy.needsConfirmation(url, allowedHttpOrigin, true, "GET")) {
            focusManager.clearFocus()
            httpPrompt = PrivateHttpPrompt(url, allowHttpsChoice = true)
        } else {
            httpPrompt = null
            if (PrivateBrowserHttpPolicy.cleartextOrigin(url) != allowedHttpOrigin) allowedHttpOrigin = null
            openPage(url)
        }
    }
    fun goBack() {
        if (fullscreen.active) { fullscreen.hide(); return }
        if (home && pageVisible) {
            home = false
            address = browser?.url.orEmpty()
            addressError = false
        } else if (browser?.canGoBack() == true) {
            browser.goBack()
        } else onClose()
    }
    fun pageAction() {
        when {
            home -> onOpenDownloads()
            browser == null -> Unit
            loading -> {
                loading = false
                message = if (pageVisible) "" else "Carregamento interrompido."
                browser.stopLoading()
            }
            !pageVisible -> submit(address)
            else -> {
                message = ""
                navigation = navigation.mainFrameStarted()
                loading = true
                progress = 0
                submission++
                browser.reload()
            }
        }
    }
    BackHandler { goBack() }
    if (overview) {
        // A placeholder card only. Never pass a private URL or preview into the shared tab model.
        val card = remember { BrowserTab().apply { title = "Guia privada" } }
        BrowserTabOverview(
            tabs = listOf(card), selected = card.id, onSelect = { overview = false },
            onClose = { onClose() }, onNew = null, onBack = { overview = false },
            onCloseAll = onClose, onReopen = {}, canReopen = false, privateMode = true,
        )
        return
    }
    httpPrompt?.let { pending ->
        BrowserAuxiliaryDialog(
            onDismissRequest = { httpPrompt = null },
            title = { Text("Conexão HTTP não criptografada") },
            text = {
                Column {
                    Text("O site ${PrivateBrowserHttpPolicy.cleartextOrigin(pending.url).orEmpty()} usa HTTP. Pessoas na rede podem ver ou alterar os dados enviados. Evite digitar senhas.")
                    if (pending.allowHttpsChoice) TextButton(onClick = {
                        if (httpPrompt == pending) {
                            httpPrompt = null
                            allowedHttpOrigin = null
                            PrivateBrowserHttpPolicy.preferredHttps(pending.url)?.let(::openPage)
                        }
                    }) { Text("Tentar HTTPS") }
                }
            },
            confirmButton = { TextButton(onClick = {
                if (httpPrompt == pending && browser != null) {
                    httpPrompt = null
                    allowedHttpOrigin = PrivateBrowserHttpPolicy.cleartextOrigin(pending.url)
                    openPage(pending.url)
                }
            }) { Text("Continuar em HTTP") } },
            dismissButton = { TextButton(onClick = { httpPrompt = null }) { Text("Cancelar") } },
        )
    }
    if (showWebViewDiagnostics) BrowserWebViewDiagnosticsDialog { showWebViewDiagnostics = false }
    if (privacyNote) BrowserAuxiliaryDialog(
        onDismissRequest = { privacyNote = false },
        title = { Text("Navegação privada") },
        text = { Text(
            "O ReiVex não grava histórico nem usa os logins das guias normais. " +
                (if (completePurgeSupported) "Os cookies do próprio site ficam separados e são apagados ao encerrar. Cookies de terceiros ficam desligados. "
                 else "Neste WebView os cookies ficam desligados, pois a limpeza completa não está disponível. ") +
                "Sites e redes ainda podem identificar sua visita."
        ) },
        confirmButton = { TextButton(onClick = { privacyNote = false }, colors = actionColors) { Text("Entendi") } },
    )
    if (downloadNote) BrowserAuxiliaryDialog(
        onDismissRequest = { downloadNote = false },
        title = { Text("Downloads") },
        text = { Text("A guia privada não encaminha links ou credenciais ao gerenciador.") },
        confirmButton = { TextButton(onClick = { downloadNote = false; onOpenDownloads() }, colors = actionColors) { Text("Abrir Downloads") } },
        dismissButton = { TextButton(onClick = { downloadNote = false }, colors = actionColors) { Text("Voltar") } },
    )
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            BrowserAddressBar(
                address = address,
                onAddressChange = { address = it.take(4096); addressError = false },
                onGo = { submit(address) },
                httpsLoaded = navigation.showsHttpsFor(address, home),
                privateMode = true,
                enabled = browser != null,
            ) {
                IconButton(onClick = { if (home) onOpenDownloads() else downloadNote = true }) {
                    Icon(Icons.Outlined.Download, "Downloads")
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Menu do navegador") }
                    BrowserApprovedDropdown(expanded = menu, onDismissRequest = { menu = false }) {
                        BrowserMenuLabel("SESSÃO PRIVADA")
                        DropdownMenuItem(
                            text = { Text("Sobre a navegação privada") },
                            leadingIcon = { Icon(Icons.Outlined.VisibilityOff, null) },
                            onClick = { menu = false; privacyNote = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Compatibilidade do WebView") },
                            leadingIcon = { Icon(Icons.Outlined.Settings, null) },
                            onClick = { menu = false; showWebViewDiagnostics = true },
                        )
                        DropdownMenuItem(
                            text = { Text("Encerrar sessão privada") },
                            leadingIcon = { Icon(Icons.Outlined.Close, null) },
                            onClick = { menu = false; onClose() },
                        )
                    }
                }
            }
            BrowserPageProgress(progress, loading = loading && !home)
            if (navigation.showsHttpFor(home)) Text(
                "Conexão não criptografada (HTTP)",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
            val banner = if (addressError) "Digite um endereço HTTP ou HTTPS válido, ou um termo de pesquisa."
                else if (!home && pageVisible) message else ""
            if (banner.isNotBlank()) Text(
                banner, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                if (browser != null) {
                    val visible = pageVisible && !home
                    // Keep the renderer and its history alive while the native home is displayed.
                    AndroidView(factory = { browser }, modifier = Modifier.matchParentSize()
                        .alpha(if (visible) 1f else 0f),
                        update = {
                            it.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        },
                    )
                    if (home) {
                        Surface(Modifier.matchParentSize(), color = MaterialTheme.colorScheme.background) {
                            BrowserStartPage(
                                search = homeSearch,
                                onSearchChange = { homeSearch = it.take(4096); addressError = false },
                                onSearch = { submit(homeSearch) },
                                recents = emptyList(), favorites = emptyList(),
                                onOpen = {}, onToggleFavorite = {}, onRemoveRecent = {}, onClearRecents = {},
                                privateMode = true,
                            )
                        }
                    } else if (!pageVisible) PrivateBrowserPlaceholder(
                        title = if (loading) "Carregando página" else "Página não aberta",
                        detail = if (loading) "A página aparecerá aqui assim que estiver pronta." else message,
                        action = if (loading) null else "Tentar novamente",
                        onAction = { submit(address) },
                    )
                } else {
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
                            rendererGone = false; address = ""; homeSearch = ""; message = ""; loading = false
                            home = true; addressError = false; navigation = PrivateBrowserNavigationState(); submission = 0; progress = 0
                            canBack = false; canForward = false; attempt++
                        },
                    )
                }
            }
            if (!keyboardVisible) ReiVexPreservedBrowserNavigationChrome {
                BrowserNavigationBar(
                    canBack = (home && pageVisible) || (!home && canBack),
                    canForward = !home && canForward,
                    tabCount = 1,
                    home = home,
                    loading = loading,
                    onBack = ::goBack,
                    onForward = { browser?.goForward() },
                    onHome = { home = true; address = ""; homeSearch = ""; addressError = false },
                    onTabs = { focusManager.clearFocus(); overview = true },
                    onAction = ::pageAction,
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
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(detail, style = MaterialTheme.typography.bodyLarge)
            if (action != null) TextButton(
                onClick = onAction,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            ) { Text(action) }

        }
    }
}
