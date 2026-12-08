package com.reivex.browser.downloads

import android.webkit.WebView
import com.reivex.browser.diagnostics.DiagnosticEvent
import com.reivex.browser.diagnostics.ReiVexDiagnostics
import androidx.annotation.UiThread
import androidx.webkit.Navigation
import androidx.webkit.NavigationListener
import androidx.webkit.Page
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Owns the bounded document grant for the isolated blob bridge, not any browser navigation. */
@UiThread
internal class GeneratedBlobBrowserNavigation(
    private val controller: GeneratedBlobWebViewController,
    private val onRevoked: () -> Unit,
) {
    private class Session(val target: GeneratedBlobWebViewController.Page) {
        val gate = GeneratedBlobNavigationGate(target.url, target.epoch)
        var committedPage: Page? = null
    }

    private var session: Session? = null
    private var observedView: WebView? = null

    fun prepare(target: GeneratedBlobWebViewController.Page): Boolean {
        close()
        if (target.scope() == null || !supportsNavigation() || !observeOnce(target.view) ||
            !controller.prepareBeforeLoad(target)) return false
        session = Session(target)
        return true
    }

    /**
     * Chromium can dispatch over its live listener list. Revocation must not mutate
     * that list from within a callback. This observer is owned by the WebView itself;
     * it becomes passive on revoke and is released by WebView.destroy().
     */
    private fun observeOnce(view: WebView): Boolean {
        if (observedView === view) return true
        if (observedView != null) return false
        val listener = object : NavigationListener {
            private fun current(): Session? = session?.takeIf { it.target.view === view }

            override fun onNavigationStarted(navigation: Navigation) {
                current()?.let { opening ->
                    verify(opening) { gate.navigationStarted(navigation, navigation.url, isDirectAppLoad(navigation)) }
                }
            }
            override fun onNavigationRedirected(navigation: Navigation) {
                current()?.let { opening -> verify(opening) { gate.revoke() } }
            }
            override fun onNavigationCompleted(navigation: Navigation) {
                current()?.let { opening -> verify(opening) {
                    val success = isDirectAppLoad(navigation) && navigation.didCommit() &&
                        !navigation.didCommitErrorPage() && navigation.statusCode in 200..299
                    val page = if (success) navigation.page else null
                    if (!gate.navigationCompleted(navigation, navigation.url, page != null)) return@verify false
                    committedPage = page
                    true
                } }
            }
            override fun onPageDeleted(page: Page) {
                if (current()?.committedPage === page) close()
            }
        }
        return try {
            WebViewCompat.addNavigationListener(view, listener)
            ReiVexDiagnostics.critical(DiagnosticEvent.BLOB_NAV_OBSERVE)
            observedView = view
            true
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    fun pageStarted(view: WebView, url: String, epoch: Long) {
        session?.takeIf { it.target.view === view }?.let { opening ->
            verify(opening) { gate.pageStarted(url, epoch) }
        }
    }

    fun visitedHistory(view: WebView, url: String, isReload: Boolean) {
        session?.takeIf { it.target.view === view }?.let { opening ->
            if (isReload || opening.target.url != url) close()
        }
    }

    fun revokeForView(view: WebView) {
        if (session?.target?.view === view) close()
    }

    fun proof(current: GeneratedBlobWebViewController.Page?): GeneratedBlobNavigationGate.Commit? {
        val opening = session ?: return null
        val loaded = current ?: return null
        if (!loaded.eligible || loaded.view !== opening.target.view || loaded.tabId != opening.target.tabId ||
            loaded.profileId != opening.target.profileId || loaded.view.url != loaded.url ||
            opening.committedPage == null) return null
        return opening.gate.committed(loaded.url, loaded.epoch)
    }

    fun ready(current: GeneratedBlobWebViewController.Page?): Boolean =
        proof(current) != null && controller.ready(current)

    suspend fun probe(current: () -> GeneratedBlobWebViewController.Page?): GeneratedBlobWebViewController.Review? =
        controller.probe { current()?.takeIf { proof(it) != null } }

    suspend fun receive(selection: GeneratedBlobWebViewController.Review, id: Int,
        current: () -> GeneratedBlobWebViewController.Page?): GeneratedDataDownloadPolicy.DecodedFile? =
        controller.receive(selection, id) { current()?.takeIf { proof(it) != null } }

    fun dismiss(selection: GeneratedBlobWebViewController.Review) = controller.dismiss(selection)

    fun close() {
        val opening = session
        session = null
        opening?.gate?.revoke()
        controller.close()
        if (opening != null) onRevoked()
    }

    /** Invoked before explicit disposal, including after the renderer has gone. */
    fun onViewDestroyed(view: WebView) {
        if (observedView !== view) return
        close()
        observedView = null
        controller.onViewDestroyed(view)
    }

    private inline fun verify(opening: Session, authorize: Session.() -> Boolean) {
        if (session !== opening) return
        if (!runCatching { opening.authorize() }.getOrDefault(false)) close()
    }

    private companion object {
        fun isDirectAppLoad(navigation: Navigation): Boolean =
            !navigation.wasInitiatedByPage() && !navigation.isSameDocument && !navigation.isReload &&
                !navigation.isHistory && !navigation.isBack && !navigation.isForward && !navigation.isRestore

        fun supportsNavigation(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.NAVIGATION_LISTENER)
        }.getOrDefault(false)
    }
}
