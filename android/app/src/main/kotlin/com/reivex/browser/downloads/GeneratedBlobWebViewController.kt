package com.reivex.browser.downloads

import android.os.SystemClock
import android.webkit.WebView
import androidx.annotation.UiThread
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * UI-thread controller for one anticipated, normal top document. The browser must invalidate it
 * before every new top-level navigation (including a same-URL reload), tab/profile change and
 * visibility loss not caused by its own native review UI. Register before the expected load, with
 * that load's unique epoch. No reload, page-world injection, real-network fallback or document
 * writes occur here. A returned file still needs explicit native review and SAF publication.
 */
@UiThread
internal class GeneratedBlobWebViewController(private val bootstrap: String) {
    data class Page(
        val view: WebView,
        val tabId: String,
        val profileId: String,
        val epoch: Long,
        val url: String,
        val eligible: Boolean,
    ) {
        internal fun scope() = GeneratedBlobDownloadPolicy.Scope.create(view, tabId, profileId, epoch, url, eligible)
    }

    private class Registration(
        val target: Page,
        val targetScope: GeneratedBlobDownloadPolicy.Scope,
        val world: JavaScriptExecutionWorld,
    ) {
        var script: ScriptHandler? = null
        var installed = false
        var channel: Channel? = null
    }

    private class Channel(val proxy: JavaScriptReplyProxy, val sourceOrigin: String)

    class Review internal constructor(internal val chooser: GeneratedBlobDownloadPolicy.Chooser) {
        val links get() = chooser.links
    }

    private class Active(
        val registration: Registration,
        val channel: Channel,
        val transfer: GeneratedBlobDownloadPolicy.Transfer,
        val currentPage: () -> Page?,
        val lease: GeneratedBlobProtocol.ReceiveLease,
    ) {
        val result = CompletableDeferred<GeneratedDataDownloadPolicy.DecodedFile?>()
    }

    private var registration: Registration? = null
    private var probing: Any? = null
    private var review: Review? = null
    private var active: Active? = null

    /**
     * The Page describes a normal eligible destination and the epoch that the caller will later
     * attest as committed. Unsolicited/cross-origin redirect destinations intentionally do not inherit it.
     */
    fun prepareBeforeLoad(target: Page): Boolean {
        close()
        val scope = target.scope() ?: return false
        if (bootstrap.isBlank() || bootstrap.length > MAX_BOOTSTRAP_CHARS || !isSupported()) return false
        return try {
            val world = WebViewCompat.getExecutionWorld(target.view, GeneratedBlobJavaScript.WORLD)
            val installing = Registration(target, scope, world)
            registration = installing
            WebViewCompat.addWebMessageListener(
                target.view, GeneratedBlobJavaScript.SINK, setOf(scope.origin), world,
            ) { view, message, origin, mainFrame, proxy ->
                onMessage(installing, view, message, origin.toString(), mainFrame, proxy)
            }
            installing.installed = true
            installing.script = WebViewCompat.addJavaScriptOnEvent(
                target.view, bootstrap, WebViewCompat.INJECTION_EVENT_DOCUMENT_END, setOf(scope.origin), world,
            )
            true
        } catch (_: Exception) {
            close()
            false
        } catch (_: LinkageError) {
            close()
            false
        }
    }

    fun ready(currentPage: Page?): Boolean {
        val owner = registration ?: return false
        val source = owner.channel ?: return false
        return currentBinding(owner, source, currentPage) != null
    }

    /** Call only after a user taps the native local-file picker action. */
    suspend fun probe(currentPage: () -> Page?): Review? {
        if (active != null || probing != null) return null
        val owner = registration ?: return null
        val source = owner.channel ?: return null
        val binding = currentBinding(owner, source, currentPage()) ?: return null
        val marker = Any()
        probing = marker
        review = null
        try {
            val code = GeneratedBlobJavaScript.probe(binding.origin, owner.target.url)
            val raw = execute(source.proxy, code)
            val live = currentBinding(owner, source, currentPage()) ?: return null
            if (probing !== marker || !binding.matches(live)) return null
            val offers = GeneratedBlobProtocol.offers(raw) ?: return null
            val chooser = GeneratedBlobDownloadPolicy.Chooser.review(live, offers) ?: return null
            return Review(chooser).also { review = it }
        } finally {
            if (probing === marker) probing = null
        }
    }

    /** Call only for the user's explicit row selection from the same native review. */
    suspend fun receive(
        selection: Review, id: Int, currentPage: () -> Page?,
    ): GeneratedDataDownloadPolicy.DecodedFile? {
        if (active != null || review !== selection) return null
        review = null
        val owner = registration ?: return null
        val source = owner.channel ?: return null
        val binding = currentBinding(owner, source, currentPage()) ?: return null
        val transfer = selection.chooser.choose(binding, id, randomNonce()) ?: return null
        val pending = Active(owner, source, transfer, currentPage,
            GeneratedBlobProtocol.ReceiveLease(transfer, SystemClock.elapsedRealtime(), SystemClock::elapsedRealtime))
        active = pending
        try {
            return withTimeoutOrNull(RECEIVE_TIMEOUT_MILLIS) {
                val start = GeneratedBlobJavaScript.start(transfer, binding.origin, owner.target.url)
                if (execute(source.proxy, start) != "true" ||
                    currentBinding(owner, source, currentPage()) == null) return@withTimeoutOrNull null
                val result = pending.result.await()
                result?.takeIf { currentBinding(owner, source, currentPage()) != null }
            }
        } finally {
            pending.lease.cancel()
            if (active === pending) active = null
            if (!pending.result.isCompleted) pending.result.cancel()
            call(source.proxy, GeneratedBlobJavaScript.cancel(transfer))
        }
    }

    fun dismiss(selection: Review) {
        if (review !== selection) return
        review = null
        registration?.channel?.let { call(it.proxy, GeneratedBlobJavaScript.cancel(null)) }
    }

    fun close() {
        val old = registration
        registration = null
        probing = null
        review = null
        active?.let(::fail)
        active = null
        // Unregister from precisely the isolated world in which the contract was installed.
        quietly { old?.script?.remove() }
        if (old?.installed == true) quietly {
            WebViewCompat.removeWebMessageListener(old.target.view, old.world, GeneratedBlobJavaScript.SINK)
        }
    }

    private fun onMessage(
        owner: Registration, source: WebView, message: WebMessageCompat,
        origin: String, isMainFrame: Boolean, proxy: JavaScriptReplyProxy,
    ) {
        if (registration !== owner || source !== owner.target.view || !isMainFrame) return
        if (GeneratedBlobDownloadPolicy.Binding.create(owner.targetScope, proxy, origin, true) == null) return
        val channel = owner.channel
        // The pre-installed top-document isolated script only sends this capability handshake on bootstrap.
        if (channel == null) {
            if (message.type == WebMessageCompat.TYPE_STRING && message.data == GeneratedBlobJavaScript.READY &&
                message.ports.isNullOrEmpty()) owner.channel = Channel(proxy, origin)
            return
        }
        if (channel.proxy !== proxy) return
        val pending = active ?: return
        if (pending.registration !== owner || pending.channel !== channel || pending.result.isCompleted) return
        if (message.type == WebMessageCompat.TYPE_STRING && message.data == GeneratedBlobJavaScript.READY) return
        val binding = currentBinding(owner, channel, pending.currentPage()) ?: return fail(pending)
        val event = try {
            if (!message.ports.isNullOrEmpty()) null
            else when (message.type) {
                WebMessageCompat.TYPE_STRING -> GeneratedBlobProtocol.control(message.data)
                WebMessageCompat.TYPE_ARRAY_BUFFER -> GeneratedBlobProtocol.chunk(message.arrayBuffer)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
        when (val step = pending.lease.receive(binding, event)) {
            GeneratedBlobProtocol.Reply.AcceptBody -> {
                val accepted = call(proxy, GeneratedBlobJavaScript.accept(pending.transfer)) { result ->
                    if (active === pending && !pending.result.isCompleted && result != "true") fail(pending)
                }
                if (!accepted) fail(pending)
            }
            is GeneratedBlobProtocol.Reply.Complete -> pending.result.complete(step.file)
            GeneratedBlobProtocol.Reply.Failed -> fail(pending)
            GeneratedBlobProtocol.Reply.Ignore, GeneratedBlobProtocol.Reply.Continue -> Unit
        }
    }

    private fun fail(pending: Active) {
        pending.lease.cancel()
        pending.result.complete(null)
        call(pending.channel.proxy, GeneratedBlobJavaScript.cancel(pending.transfer))
    }

    private fun currentBinding(
        owner: Registration, channel: Channel, current: Page?,
    ): GeneratedBlobDownloadPolicy.Binding? {
        if (registration !== owner || owner.channel !== channel || current == null ||
            current.view.url != current.url) return null
        val scope = current.scope() ?: return null
        if (!owner.targetScope.matches(scope)) return null
        return GeneratedBlobDownloadPolicy.Binding.create(scope, channel.proxy, channel.sourceOrigin, true)
    }

    private suspend fun execute(proxy: JavaScriptReplyProxy, script: String): String? =
        withTimeoutOrNull(EXECUTE_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val launched = call(proxy, script) { value ->
                    if (continuation.isActive) continuation.resume(value)
                }
                if (!launched && continuation.isActive) continuation.resume(null)
            }
        }

    private fun call(proxy: JavaScriptReplyProxy, script: String, outcome: ((String?) -> Unit)? = null): Boolean =
        try {
            val receiver = outcome?.let { callback ->
                object : WebViewOutcomeReceiver<String, JavaScriptExecutionException> {
                    override fun onResult(result: String) = callback(result)
                    override fun onError(error: JavaScriptExecutionException) = callback(null)
                }
            }
            proxy.executeJavaScript(script, receiver)
            true
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }

    private fun randomNonce(): String {
        val data = ByteArray(16).also(RANDOM::nextBytes)
        return buildString(32) {
            for (byte in data) {
                val value = byte.toInt() and 255
                append(HEX[value ushr 4]).append(HEX[value and 15])
            }
        }
    }

    private fun quietly(action: () -> Unit) {
        try { action() } catch (_: Exception) { /* fail closed without logging page data */ }
        catch (_: LinkageError) { /* an incompatible WebView provider must not block navigation */ }
    }

    companion object {
        private const val MAX_BOOTSTRAP_CHARS = 32 * 1024
        private const val EXECUTE_TIMEOUT_MILLIS = 2_500L
        private const val RECEIVE_TIMEOUT_MILLIS = 16_000L
        private const val HEX = "0123456789abcdef"
        private val RANDOM by lazy { SecureRandom() }

        fun isSupported(): Boolean = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }
}
