package com.reivex.browser.downloads

import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import com.reivex.browser.profiles.isProfileId
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal typealias DownloadCookieProvider = (String) -> String?

internal const val DOWNLOAD_EXTERNAL_SESSION_ISOLATED = "externalSessionIsolated"

/** Earlier releases marked exact external ACTION_VIEW tasks only for first-GET behavior. */
internal fun hasIsolatedDownloadSession(
    payload: JSONObject,
    legacyExternalInitialGet: Boolean = false,
): Boolean = !payload.optBoolean("browserProfileBound") &&
    (payload.opt(DOWNLOAD_EXTERNAL_SESSION_ISOLATED) as? Boolean ?: legacyExternalInitialGet)

/** Explicit intent/site credentials remain usable on the exact origin, never through the browser jar. */
internal inline fun isolatedDownloadCookieProvider(
    isolated: Boolean,
    browserCookieProvider: () -> DownloadCookieProvider,
): DownloadCookieProvider = if (isolated) ({ _ -> null }) else browserCookieProvider()

/** Default cookies are available only to legacy items with no browser origin. */
internal fun effectiveDownloadCookieProvider(
    provider:DownloadCookieProvider?,
    browserProfileBound:Boolean,
):DownloadCookieProvider = provider ?: if(browserProfileBound)
    throw DownloadSessionUnavailableException() else DownloadSessionHeaders::cookieForTarget

internal class DownloadSessionUnavailableException(cause: Throwable? = null) :
    IOException("O perfil que iniciou este download não está disponível. A sessão foi protegida e os bytes parciais foram preservados.", cause)

internal class DownloadProfileMismatchException :
    IllegalArgumentException("Este download pertence a outro perfil. Adicione o link como um novo download.")

/** Pure routing seam: named profiles can never fall through to the default cookie store. */
internal class ProfileBoundCookieResolver(
    private val defaultCookie: (String) -> String?,
    private val namedCookie: (String, String) -> String?,
) {
    fun cookie(workspaceId: String, url: String): String? = when {
        workspaceId == DEFAULT_BROWSER_PROFILE_ID -> defaultCookie(url)
        isProfileId(workspaceId) -> namedCookie(workspaceId, url)
        else -> throw DownloadSessionUnavailableException()
    }
}

/** Reads cookies only from the WebView profile that created the queued item. */
internal object DownloadSessionHeaders {
    private const val PROFILE_LOOKUP_TIMEOUT_MS=5_000L
    /** Legacy callers without a browser source intentionally use the default profile. */
    fun cookieForTarget(url: String): String? = readDefaultCookie(url)

    /**
     * Synchronous entry point. ProfileStore itself is UI-thread-only in the
     * installed WebKit API; the only off-main blocking section is acquisition
     * of the already-persistent Profile's CookieManager.
     */
    fun cookieProvider(
        context: Context,
        workspaceId: String,
        browserProfileBound: Boolean = false,
    ): DownloadCookieProvider {
        if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) return { url -> readDefaultCookie(url) }
        if (!browserProfileBound || !isProfileId(workspaceId)) throw DownloadSessionUnavailableException()
        val manager = if (Looper.myLooper() == Looper.getMainLooper()) {
            namedCookieManager(context, workspaceId)
        } else {
            runBlocking {
                withTimeoutOrNull(PROFILE_LOOKUP_TIMEOUT_MS) {
                    withContext(Dispatchers.Main.immediate) { namedCookieManager(context, workspaceId) }
                }
            } ?: throw DownloadSessionUnavailableException()
        }
        return namedCookieProvider(context, workspaceId, manager)
    }

    /** Suspendable entry point for transfer workers; WebKit profile lookup stays on Main. */
    suspend fun cookieProviderSuspending(
        context: Context,
        workspaceId: String,
        browserProfileBound: Boolean = false,
    ): DownloadCookieProvider {
        if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) return { url -> readDefaultCookie(url) }
        if (!browserProfileBound || !isProfileId(workspaceId)) throw DownloadSessionUnavailableException()
        val manager = withTimeoutOrNull(PROFILE_LOOKUP_TIMEOUT_MS) {
            withContext(Dispatchers.Main.immediate) { namedCookieManager(context, workspaceId) }
        } ?: throw DownloadSessionUnavailableException()
        return namedCookieProvider(context, workspaceId, manager)
    }

    fun cookieForTarget(context: Context, workspaceId: String, url: String,
        browserProfileBound: Boolean = true): String? =
        cookieProvider(context, workspaceId, browserProfileBound)(url)

    fun flush(context: Context, workspaceId: String, browserProfileBound: Boolean = true) {
        if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) {
            // CookieManager may not have been initialized in a background-only
            // process; old default-profile queue entries remain usable without it.
            runCatching { CookieManager.getInstance().flush() }
            return
        }
        if (!browserProfileBound) throw DownloadSessionUnavailableException()
        val manager = if (Looper.myLooper() == Looper.getMainLooper()) namedCookieManager(context, workspaceId)
            else runBlocking {
                withTimeoutOrNull(PROFILE_LOOKUP_TIMEOUT_MS) {
                    withContext(Dispatchers.Main.immediate) { namedCookieManager(context, workspaceId) }
                }
            } ?: throw DownloadSessionUnavailableException()
        manager.flush()
    }

    fun resolve(
        context: Context,
        url: String,
        provided: Map<String, String>,
        workspaceId: String = DEFAULT_BROWSER_PROFILE_ID,
        browserProfileBound: Boolean = false,
    ): Map<String, String> = resolve(
        context, url, provided, cookieProvider(context, workspaceId, browserProfileBound), browserProfileBound,
    )

    internal fun resolve(
        context: Context,
        url: String,
        provided: Map<String, String>,
        cookieProvider: DownloadCookieProvider,
        browserProfileBound: Boolean = false,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for ((name, value) in provided) {
            // A browser-bound download never accepts a Cookie header captured
            // from an intent or carried over from another workspace. Cookie
            // scope and value come only from that profile's manager for this
            // exact URL, including when the manager reports no cookies.
            if (browserProfileBound && name.equals("Cookie", ignoreCase = true)) continue
            if (name.length in 1..64 && name.all { it.isLetterOrDigit() || it == '-' } &&
                value.length <= 16384 && value.none { it == '\r' || it == '\n' }) {
                result[name] = value
            }
        }
        val valid = runCatching { URL(DownloadHttp.validateUrl(url).toASCIIString()) }.getOrNull()
            ?: return result
        fun exists(name: String) = result.keys.any { it.equals(name, true) }
        if (browserProfileBound || !exists("Cookie")) {
            // Drop any case-variant too, even when the profile has no cookie.
            result.keys.filter { it.equals("Cookie", ignoreCase = true) }.toList().forEach(result::remove)
            cookieProvider(valid.toString())?.takeIf(::validHeaderValue)?.let { result["Cookie"] = it }
        }
        if (!exists("User-Agent")) {
            val agent = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
                ?.takeIf { it.isNotBlank() && it.length <= 1024 && it.none { c -> c == '\r' || c == '\n' } }
            if (agent != null) result["User-Agent"] = agent
        }
        return result
    }

    private fun namedCookieManager(context: Context, workspaceId: String): CookieManager {
        if (!isProfileId(workspaceId)) throw DownloadSessionUnavailableException()
        val repository = BrowserProfileRepository(context.applicationContext)
        val profile = repository.profile(workspaceId) ?: throw DownloadSessionUnavailableException()
        val name = profile.webViewName ?: throw DownloadSessionUnavailableException()
        if (!runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false))
            throw DownloadSessionUnavailableException()
        val webProfile = try {
            ProfileStore.getInstance().getProfile(name)
        } catch (error: Exception) {
            throw DownloadSessionUnavailableException(error)
        } ?: throw DownloadSessionUnavailableException()
        if (webProfile.name != name) throw DownloadSessionUnavailableException()
        return webProfile.cookieManager
    }

    private fun namedCookieProvider(
        context: Context,
        workspaceId: String,
        manager: CookieManager,
    ): DownloadCookieProvider {
        val repository = BrowserProfileRepository(context.applicationContext)
        val expectedName = repository.profile(workspaceId)?.webViewName
            ?: throw DownloadSessionUnavailableException()
        return { url ->
            // A pending deletion immediately removes this profile's authority to
            // send cookies, even if WebView has not yet finished physical cleanup.
            if (repository.profile(workspaceId)?.webViewName != expectedName)
                throw DownloadSessionUnavailableException()
            readCookie(manager, url, workspaceId)
        }
    }

    private fun readDefaultCookie(url: String): String? {
        if (runCatching { DownloadHttp.validateUrl(url) }.isFailure) return null
        return runCatching { CookieManager.getInstance().getCookie(url) }
            .getOrNull()?.takeIf(::validHeaderValue)
    }

    private fun readCookie(manager: CookieManager, url: String, workspaceId: String): String? {
        if (runCatching { DownloadHttp.validateUrl(url) }.isFailure) return null
        return try {
            manager.getCookie(url)?.takeIf(::validHeaderValue)
        } catch (error: Exception) {
            if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) null
            else throw DownloadSessionUnavailableException(error)
        }
    }

    private fun validHeaderValue(value: String): Boolean = value.isNotBlank() && value.length <= 16384 &&
        value.none { it == '\r' || it == '\n' }
}
