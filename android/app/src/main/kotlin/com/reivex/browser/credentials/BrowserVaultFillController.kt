package com.reivex.browser.credentials

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

/** Owns one native-to-isolated-world channel scoped to an explicit HTTPS load. */
internal class BrowserVaultFillController(context: Context) {
    private val app = context.applicationContext
    private val bootstrap by lazy {
        runCatching { app.assets.open("reivex_credential_fill.js").bufferedReader().use { it.readText() } }.getOrNull()
    }
    private var view: WebView? = null
    private var world: JavaScriptExecutionWorld? = null
    private var script: ScriptHandler? = null
    private var generation = 0L
    private var channel: Channel? by mutableStateOf(null)

    internal data class Channel(val source: WebView, val origin: String, val proxy: JavaScriptReplyProxy)
    internal data class Pending(
        val channel: Channel,
        val token: String,
        val form: BrowserCredentialFillRequest.Form,
        val request: BrowserCredentialFillRequest,
    ) {
        val origin: String get() = request.origin
        override fun toString() = "BrowserVaultFill.Pending"
    }

    fun ready(page: BrowserCredentialFillRequest.Page?): Boolean = current(page) != null

    fun prepareExplicitLoad(target: WebView, url: String) {
        close()
        val origin = BrowserCredentialFillRequest.exactHttpsOrigin(url) ?: return
        if (Build.VERSION.SDK_INT < 30 ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD) ||
            app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure != true) return
        val code = bootstrap ?: return
        val registration = generation
        try {
            val isolated = WebViewCompat.getExecutionWorld(target, "ReiVexCredentialFill")
            view = target
            world = isolated
            WebViewCompat.addWebMessageListener(target, BRIDGE, setOf(origin), isolated) {
                source, message, sourceOrigin, mainFrame, proxy ->
                if (generation == registration && source === view && source === target && mainFrame &&
                    BrowserCredentialFillRequest.exactHttpsOrigin(sourceOrigin.toString()) == origin &&
                    message.data == "ready") {
                    channel = Channel(target, origin, proxy)
                }
            }
            script = WebViewCompat.addJavaScriptOnEvent(
                target, code, WebViewCompat.INJECTION_EVENT_DOCUMENT_END, setOf(origin), isolated,
            )
        } catch (_: Exception) {
            close()
        }
    }

    fun close() {
        generation++
        channel = null
        val attached = view
        val isolated = world
        runCatching { script?.remove() }
        if (attached != null && isolated != null)
            runCatching { WebViewCompat.removeWebMessageListener(attached, isolated, BRIDGE) }
        view = null
        world = null
        script = null
    }

    private fun current(page: BrowserCredentialFillRequest.Page?): Channel? {
        if (page == null || !page.foregroundNormalMainPage || page.currentUrl != page.committedUrl) return null
        return channel?.takeIf { c ->
            page.view === c.source &&
                BrowserCredentialFillRequest.exactHttpsOrigin(page.committedUrl) == c.origin
        }
    }

    suspend fun probe(page: () -> BrowserCredentialFillRequest.Page?): Pending? {
        val initial = page() ?: return null
        val source = current(initial) ?: return null
        val data = parse(execute(source.proxy, "globalThis.__reiVexCredentialFill.probe()")) ?: return null
        if (current(page()) !== source || initial != page()) return null
        val token = data.optString("token").takeIf { TOKEN.matches(it) } ?: return null
        val form = BrowserCredentialFillRequest.Form(
            source.proxy, Any(), data.optString("url"), data.optString("action"), "POST",
            topLevel = true, visibleEditableEmptyPair = true, targetsSelf = true, hasSubmitOverrides = false,
        )
        val request = BrowserCredentialFillRequest.review(initial, form) ?: return null
        return Pending(source, token, form, request)
    }

    suspend fun fill(
        activity: Activity, pending: Pending, page: () -> BrowserCredentialFillRequest.Page?,
    ): String {
        try {
            if (Build.VERSION.SDK_INT < 30 || !matches(pending, page) ||
                !pending.request.confirm(page(), pending.form)) return changed()
            val profile = page()?.profileId ?: return changed()
            val vault = AndroidCredentialVault(app, profile)
            withContext(Dispatchers.IO) { vault.ensureReady() }
            if (!matches(pending, page)) return changed()
            val authenticated = authenticate(activity)
            if (!authenticated) return "Autenticação cancelada ou indisponível."
            if (!matches(pending, page) || !pending.request.authenticated(true, page(), pending.form) ||
                !pending.request.canReadVault(page(), pending.form)) return changed()
            val secret = withContext(Dispatchers.IO) { vault.reveal(pending.origin) }
                ?: return "Não há dados salvos no cofre para este site."
            if (secret.origin != pending.origin || !matches(pending, page) ||
                !pending.request.consume(page(), pending.form)) return changed()
            val command = "globalThis.__reiVexCredentialFill.fill(" +
                listOf(pending.token, pending.origin, pending.form.documentUrl, secret.username, secret.password)
                    .joinToString(",") { quote(it) } + ")"
            return when (execute(pending.channel.proxy, command)) {
                "true" -> "Campos preenchidos. Confira antes de entrar."
                "false" -> changed()
                else -> "Não foi possível confirmar o preenchimento. Confira os campos."
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return "Não foi possível concluir o preenchimento seguro."
        } finally {
            pending.request.cancel()
        }
    }

    private suspend fun matches(pending: Pending, page: () -> BrowserCredentialFillRequest.Page?): Boolean {
        if (current(page()) !== pending.channel) return false
        val data = parse(execute(pending.channel.proxy,
            "globalThis.__reiVexCredentialFill.recheck(${quote(pending.token)})")) ?: return false
        return current(page()) === pending.channel && data.optString("token") == pending.token &&
            data.optString("url") == pending.form.documentUrl && data.optString("action") == pending.form.actionUrl
    }

    private fun changed() = "O site ou formulário mudou. Nada foi preenchido."

    private suspend fun execute(proxy: JavaScriptReplyProxy, script: String): String? =
        withTimeoutOrNull(2_000L) {
            suspendCancellableCoroutine { continuation ->
                proxy.executeJavaScript(script, object : WebViewOutcomeReceiver<String, JavaScriptExecutionException> {
                    override fun onResult(result: String) {
                        if (continuation.isActive) continuation.resume(result)
                    }
                    override fun onError(error: JavaScriptExecutionException) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                })
            }
        }

    @RequiresApi(30)
    private suspend fun authenticate(activity: Activity): Boolean = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        BiometricPrompt.Builder(activity)
            .setTitle("Preencher senha do cofre")
            .setSubtitle("Confirme a identidade no Android")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build().authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (continuation.isActive) continuation.resume(true)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (continuation.isActive) continuation.resume(false)
                }
            })
    }

    private companion object {
        const val BRIDGE = "reiVexFillReady"
        val TOKEN = Regex("[0-9a-f]{32}")
        fun parse(value: String?): JSONObject? = value?.takeIf { it.length <= 40_000 }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        fun quote(value: String): String =
            JSONObject.quote(value).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    }
}
