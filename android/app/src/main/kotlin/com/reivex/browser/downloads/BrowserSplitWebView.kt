package com.reivex.browser.downloads

import com.reivex.browser.diagnostics.BrowserDiagnosticSelection
import com.reivex.browser.diagnostics.BrowserWebTrace
import com.reivex.browser.diagnostics.DiagnosticEvent

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SafeBrowsingResponse
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.Profile
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope

internal data class BrowserSplitPreferences(
    val blockThirdPartyCookies: Boolean,
    val defaultDesktop: Boolean,
    val mobileUserAgent: String,
    val desktopUserAgent: String?,
    val defaultTextZoom: Int,
    val siteDisplay: Set<String>,
    val siteImagesDisabled: Set<String>,
    val siteTextZoom: Set<String>,
    val darkening: BrowserPageDarkening.Mode,
    val siteJavaScriptBlocked: Set<String> = emptySet(),
    val siteThirdPartyBlocked: Set<String> = emptySet(),
    val customUserAgent: String? = null,
)

/** Owns only the secondary renderer. Site/profile integrations enter through its scoped preferences. */
internal class BrowserSplitWebView(
    private val request: BrowserSplitRequest,
    private val scope: CoroutineScope,
    private val sessionCurrent: () -> Boolean,
    private val bindProfile: (WebView) -> CookieManager?,
    preferences: BrowserSplitPreferences,
    private val isolation: BrowserDiagnosticSelection = BrowserDiagnosticSelection.STANDARD,
) {
    private var preferences = preferences
    private val siteControls = BrowserSiteControlPolicy()
    private val userAgentBoundary = BrowserUserAgentBoundary()
    private var view: WebView? = null
    private var webTrace: BrowserWebTrace? = null
    private var cosmeticReplies: BrowserCosmeticReplyLifetime? = null
    private var cookieManager: CookieManager? = null
    private val requestsAllowed = AtomicBoolean(false)
    private val currentPage = AtomicReference("")
    private var committedAddress: String? = null
    private var retryAddress = request.address
    var visibleAddress by mutableStateOf(request.address)
        private set
    var backAvailable by mutableStateOf(false)
        private set
    var forwardAvailable by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    fun attach(container: FrameLayout) {
        if (!sessionCurrent()) return fail("A sessão do segundo painel não está mais disponível.")
        val browser = try { WebView(container.context) } catch (_: RuntimeException) {
            return fail("O WebView não conseguiu abrir o segundo painel.")
        }
        view = browser
        val trace = BrowserWebTrace().also { webTrace = it }
        trace.record(DiagnosticEvent.WEBVIEW_CREATED, 2)
        try {
            // The profile is bound before querying settings, cookies or issuing any navigation.
            val manager = bindProfile(browser) ?: error("Perfil indisponível")
            cookieManager = manager
            configure(browser)
            updatePreferences(preferences)
            val replies = BrowserCosmeticReplyLifetime(scope, trace)
            cosmeticReplies = replies
            BrowserAdBlock.install(container.context.applicationContext, browser, replies, isolation)
            container.addView(browser, FrameLayout.LayoutParams(-1, -1))
            requestsAllowed.set(true)
            ready = true
            load(request.address)
        } catch (_: RuntimeException) {
            close()
            fail("Não foi possível aplicar o perfil e as proteções no segundo painel.")
        } catch (_: LinkageError) {
            close()
            fail("Este WebView não oferece as proteções necessárias ao segundo painel.")
        } catch (_: java.io.IOException) {
            close()
            fail("Não foi possível preparar os filtros do segundo painel.")
        }
    }

    fun load(address: String) {
        val browser = active() ?: return
        val next = BrowserSplitPolicy.httpsAddress(address) ?: return fail("O segundo painel aceita endereços HTTPS.")
        retryAddress = next
        visibleAddress = next
        beforeNavigation(browser, next, explicit = true)
        browser.loadUrl(next)
    }

    fun back() = navigateHistory(-1)
    fun forward() = navigateHistory(1)

    fun reloadOrStop() {
        val browser = active() ?: return
        if (loading) {
            browser.stopLoading()
            loading = false
        } else {
            val url = committedAddress
            if (url == null || url != currentPage.get()) load(retryAddress)
            else {
                beforeNavigation(browser, url, explicit = true)
                browser.reload()
            }
        }
    }

    private fun navigateHistory(delta: Int) {
        val browser = active() ?: return
        val history = browser.copyBackForwardList()
        val index = history.currentIndex + delta
        if (index !in 0 until history.size) return
        val entry = history.getItemAtIndex(index) ?: return
        val target = BrowserSplitPolicy.httpsAddress(entry.url.orEmpty()) ?: return
        beforeNavigation(browser, target)
        browser.goBackOrForward(delta)
    }

    fun updatePreferences(next: BrowserSplitPreferences) {
        val browser = view ?: return
        check(sessionCurrent())
        preferences = next
        val manager = requireNotNull(cookieManager)
        val accept = siteControls.acceptsThirdPartyCookies(next.blockThirdPartyCookies)
        if (!accept || !loading) {
            manager.setAcceptThirdPartyCookies(browser, accept)
            check(manager.acceptThirdPartyCookies(browser) == accept)
        }
        BrowserPageDarkening.apply(browser, next.darkening)
        applySiteDisplay(browser, currentPage.get(), committedAddress == currentPage.get())
    }

    fun applyPreferences(next: BrowserSplitPreferences) {
        if (preferences == next) return
        try {
            updatePreferences(next)
        } catch (_: RuntimeException) {
            close()
            fail("Não foi possível atualizar as proteções do segundo painel.")
        } catch (_: LinkageError) {
            close()
            fail("As proteções do segundo painel deixaram de estar disponíveis.")
        }
    }

    fun resume() { active()?.onResume() }
    fun pause() { view?.onPause() }

    fun close() = release(rendererGone = false)

    private fun release(rendererGone: Boolean) {
        val trace = webTrace
        webTrace = null
        trace?.record(DiagnosticEvent.WEBVIEW_RELEASE_BEGIN, 2)
        cosmeticReplies?.close()
        cosmeticReplies = null
        requestsAllowed.set(false)
        val browser = view ?: return
        view = null
        cookieManager = null
        ready = false
        loading = false
        backAvailable = false
        forwardAvailable = false
        if (!rendererGone) {
            browser.stopLoading()
            browser.onPause()
        }
        (browser.parent as? ViewGroup)?.removeView(browser)
        browser.destroy()
        trace?.record(DiagnosticEvent.WEBVIEW_LISTENERS_RELEASED, 2)
        trace?.record(DiagnosticEvent.WEBVIEW_DESTROYED, 2)
    }

    @Suppress("DEPRECATION")
    private fun configure(browser: WebView) {
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setGeolocationEnabled(false)
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            mediaPlaybackRequiresUserGesture = true
            saveFormData = false
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        if (Build.VERSION.SDK_INT >= 26) browser.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        browser.setDownloadListener { _, _, _, _, _ ->
            if (active() != null) notice = "Downloads estão disponíveis na guia principal."
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, message: Message): Boolean {
                if (active() === view) notice = "O segundo painel não abre pop-ups."
                return false
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                request.deny()
                if (active() != null) notice = "Permissões de sites estão disponíveis na guia principal."
            }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, false, false)
            }
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                callback.onReceiveValue(null)
                if (active() === view) notice = "Abra este site na guia principal para selecionar arquivos."
                return true
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                callback.onCustomViewHidden()
                if (active() != null) notice = "A tela cheia de vídeo está disponível na guia principal."
            }
            override fun onShowCustomView(view: View, orientation: Int, callback: CustomViewCallback) =
                onShowCustomView(view, callback)
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!requestsAllowed.get()) return deniedResponse()
                if (!BrowserSplitPolicy.permitsRequest(request.url.toString(), request.method, request.isForMainFrame)) {
                    if (request.isForMainFrame) view.post {
                        if (active() === view) fail("Esta navegação exige a guia principal. O segundo painel aceita apenas páginas HTTPS.")
                    }
                    return deniedResponse()
                }
                if (!request.isForMainFrame && BrowserAdBlock.blocked(
                        request, currentPage.get(), profileId = this@BrowserSplitWebView.request.session.profileId,
                        useNativeEngine = isolation.nativeAdBlock,
                    )) return deniedResponse()
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (active() !== view) return true
                val url = request.url.toString()
                if (!BrowserSplitPolicy.permitsRequest(url, request.method, request.isForMainFrame)) {
                    notice = "O segundo painel aceita somente navegação HTTPS compatível."
                    return true
                }
                if (!request.isForMainFrame)
                    return BrowserAdBlock.blocked(request, currentPage.get(),
                        profileId = this@BrowserSplitWebView.request.session.profileId, useNativeEngine = isolation.nativeAdBlock)
                beforeNavigation(view, url)
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (active() !== view) return
                cosmeticReplies?.onPageStarted()
                val address = BrowserSplitPolicy.httpsAddress(url)
                if (address == null) {
                    view.stopLoading()
                    view.visibility = View.INVISIBLE
                    fail("O segundo painel bloqueou uma página fora de HTTPS.")
                    return
                }
                if (currentPage.get() != address || !loading) beforeNavigation(view, address)
                retryAddress = address
                visibleAddress = address
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (active() !== view || view.url != url || BrowserSplitPolicy.httpsAddress(url) == null) return
                committedAddress = url
                currentPage.set(url)
                applySiteDisplay(view, url, committed = true)
                view.visibility = View.VISIBLE
                publishHistory(view)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (active() !== view || view.url != url) return
                loading = false
                publishHistory(view)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (active() !== view || BrowserSplitPolicy.httpsAddress(url) == null) return
                visibleAddress = url
                publishHistory(view)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && active() === view) {
                    if (notice == null) fail("Não foi possível carregar o segundo painel.") else loading = false
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame && active() === view) fail("O site respondeu com erro no segundo painel.")
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (active() === view) fail("O segundo painel bloqueou uma conexão com certificado inválido.")
            }

            override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
                request.cancel()
                if (active() === view) fail("O segundo painel não usa certificados de cliente.")
            }
            override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                handler.cancel()
                if (active() === view) fail("Abra o site na guia principal para autenticação HTTP.")
            }

            override fun onSafeBrowsingHit(view: WebView, request: WebResourceRequest, threat: Int, callback: SafeBrowsingResponse) {
                if (Build.VERSION.SDK_INT >= 27) callback.backToSafety(false)
                if (active() === view) fail("O WebView bloqueou uma página considerada perigosa.")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (this@BrowserSplitWebView.view === view) {
                    release(rendererGone = true)
                    fail("O segundo painel foi encerrado pelo WebView. Feche o painel e abra novamente.")
                }
                return true
            }
        }
    }

    private fun active(): WebView? = view?.takeIf { requestsAllowed.get() && sessionCurrent() }

    private fun beforeNavigation(view: WebView, url: String, explicit: Boolean = false) {
        currentPage.set(url)
        loading = true
        notice = null
        applySiteDisplay(view, url, committed = false, setAgent = explicit)
    }

    private fun applySiteDisplay(view: WebView, url: String, committed: Boolean, setAgent: Boolean = false) {
        val p = preferences
        cookieManager?.let { manager ->
            siteControls.forMainFrame(url, true, BrowserSiteControlPreferences(
                p.siteJavaScriptBlocked, p.siteImagesDisabled, p.siteThirdPartyBlocked,
            ), p.blockThirdPartyCookies)?.restrict(view, manager)
        }
        view.settings.apply {
            // WebView may restart an in-progress request if the user agent
            // changes. Apply it only before explicit load or refresh.
            if (setAgent) {
                val desktop = p.desktopUserAgent != null && BrowserSitePreferences.resolve(
                    BrowserSitePreferences.forOrigin(p.siteDisplay, url), p.defaultDesktop,
                )
                val builtIn = if (desktop) p.desktopUserAgent ?: p.mobileUserAgent else p.mobileUserAgent
                val agent = userAgentBoundary.forNavigation(builtIn, p.customUserAgent)
                if (userAgentString != agent) userAgentString = agent
                loadWithOverviewMode = desktop
            }
            textZoom = if (committed) BrowserSitePreferences.textScaleForOrigin(p.siteTextZoom, url, p.defaultTextZoom)
                else p.defaultTextZoom
        }
    }

    private fun publishHistory(browser: WebView) {
        backAvailable = browser.canGoBack()
        forwardAvailable = browser.canGoForward()
    }

    private fun fail(message: String) {
        loading = false
        notice = message
    }

    private fun deniedResponse() = WebResourceResponse(
        "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()),
    )
}

/** Returns only the exact cookie manager for both verified panes, with no named-to-default fallback. */
internal fun bindBrowserSplitProfile(primary: WebView, secondary: WebView, expectedName: String?): CookieManager? {
    val multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    if (expectedName == null) {
        if (multiProfile && (WebViewCompat.getProfile(primary).name != Profile.DEFAULT_PROFILE_NAME ||
                WebViewCompat.getProfile(secondary).name != Profile.DEFAULT_PROFILE_NAME)) return null
        return if (multiProfile) WebViewCompat.getProfile(secondary).cookieManager else CookieManager.getInstance()
    }
    var verified: CookieManager? = null
    val bound = BrowserSplitPolicy.bindNamedProfile(expectedName, multiProfile) { name ->
        if (WebViewCompat.getProfile(primary).name != name) return@bindNamedProfile false
        WebViewCompat.setProfile(secondary, name)
        val profile = WebViewCompat.getProfile(secondary)
        if (profile.name != name) return@bindNamedProfile false
        verified = profile.cookieManager
        true
    }
    return verified.takeIf { bound }
}
