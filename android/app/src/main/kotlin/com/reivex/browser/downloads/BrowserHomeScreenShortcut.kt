package com.reivex.browser.downloads

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.reivex.browser.R
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.security.MessageDigest
import java.util.concurrent.Executor

/** Policy and Android pin request for a user-confirmed shortcut to the current normal page. */
internal object BrowserHomeScreenShortcut {
    const val ROUTE_CATEGORY = "com.reivex.browser.category.HOME_PAGE_SHORTCUT"
    internal const val EXPORTED_BROWSER_ALIAS = "com.reivex.browser.BrowserShortcutHandler"
    private const val MAX_URL_LENGTH = 2048

    internal data class Prepared(
        val url: String,
        /** Deliberately uses only the host; page titles can contain private page content. */
        val label: String,
    )

    internal enum class RejectReason {
        EMPTY_OR_TOO_LONG,
        INVALID_URL,
        NOT_HTTPS,
        CREDENTIALS,
        QUERY_OR_FRAGMENT,
        LOCAL_HOST,
        SENSITIVE_ROUTE,
        DIRECT_DOWNLOAD,
        NOT_LOADED,
        PRIVATE_MODE,
        NON_DEFAULT_PROFILE,
    }

    internal sealed interface Eligibility {
        data class Eligible(val prepared: Prepared) : Eligibility
        data class Rejected(val reason: RejectReason) : Eligibility
    }

    internal enum class PinResult {
        /** The launcher accepted the request; this does not mean the user pinned it. */
        REQUEST_ACCEPTED_AWAITING_LAUNCHER,
        NOT_CONFIRMED,
        API_UNSUPPORTED,
        LAUNCHER_UNSUPPORTED,
        REQUEST_REJECTED,
        REQUEST_FAILED,
    }

    internal fun prepare(
        currentUrl: String?,
        loaded: Boolean,
        privateMode: Boolean,
        profileId: String,
        directDownload: Boolean,
    ): Eligibility {
        if (!loaded) return Eligibility.Rejected(RejectReason.NOT_LOADED)
        if (privateMode) return Eligibility.Rejected(RejectReason.PRIVATE_MODE)
        if (profileId != DEFAULT_BROWSER_PROFILE_ID) {
            return Eligibility.Rejected(RejectReason.NON_DEFAULT_PROFILE)
        }
        if (directDownload) return Eligibility.Rejected(RejectReason.DIRECT_DOWNLOAD)
        val raw = currentUrl?.takeIf { it.isNotBlank() }
            ?: return Eligibility.Rejected(RejectReason.EMPTY_OR_TOO_LONG)
        if (raw.length > MAX_URL_LENGTH || raw.any { it.code <= 0x20 || it.code == 0x7f }) {
            return Eligibility.Rejected(RejectReason.EMPTY_OR_TOO_LONG)
        }

        val uri = try {
            URI(raw)
        } catch (_: Exception) {
            return Eligibility.Rejected(RejectReason.INVALID_URL)
        }
        if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            return Eligibility.Rejected(RejectReason.NOT_HTTPS)
        }
        if (uri.rawUserInfo != null) return Eligibility.Rejected(RejectReason.CREDENTIALS)
        if (uri.port != -1 && uri.port !in 1..65535) return Eligibility.Rejected(RejectReason.INVALID_URL)
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return Eligibility.Rejected(RejectReason.QUERY_OR_FRAGMENT)
        }
        val decodedPath = runCatching {
            URLDecoder.decode(uri.rawPath.orEmpty(), StandardCharsets.UTF_8.name())
        }.getOrDefault(uri.rawPath.orEmpty())
        if (decodedPath.any { it.code <= 0x1f || it.code == 0x7f }) {
            return Eligibility.Rejected(RejectReason.EMPTY_OR_TOO_LONG)
        }
        val host = uri.host.trim('[', ']').trimEnd('.').lowercase(Locale.ROOT)
        if (isLocalHost(host)) return Eligibility.Rejected(RejectReason.LOCAL_HOST)
        if (isSensitiveRoute(uri.rawPath.orEmpty()) || isSensitiveRoute("/${host.substringBefore('.')}")) {
            return Eligibility.Rejected(RejectReason.SENSITIVE_ROUTE)
        }
        if (BrowserNavigationUxPolicy.closedNormalTabTarget(raw, null, false, false) == null) {
            return Eligibility.Rejected(RejectReason.DIRECT_DOWNLOAD)
        }

        // Keep the address byte-for-byte as displayed for the confirmation preview and launcher.
        return Eligibility.Eligible(Prepared(raw, host))
    }

    internal fun supported(activity: Activity): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && runCatching {
            activity.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported == true
        }.getOrDefault(false)

    internal fun routeAddress(action: String?, url: String?, profileId: String, privateMode: Boolean): String? {
        if (action != Intent.ACTION_VIEW) return null
        return (prepare(url, loaded = true, privateMode = privateMode, profileId = profileId,
            directDownload = false) as? Eligibility.Eligible)?.prepared?.url
    }

    /**
     * Makes the explicit, plain-URL route used by the shortcut. The receiver must recognize
     * [ROUTE_CATEGORY] and fail closed outside the default normal profile. The category is
     * routable, not trusted, and never authorizes visiting a new profile or passing extras.
     */
    internal fun targetIntent(activity: Activity, prepared: Prepared): Intent =
        // Route through the dedicated exported alias, not the activity
        // itself: DownloadBrowserActivity became exported=false in #57/#58,
        // and a pinned shortcut is launched by the launcher (another app),
        // which cannot start a non-exported activity. The alias is never
        // toggled by the advanced "disable browser URLs" setting (unlike
        // BrowserUrlHandler), and the receiver still validates the address
        // via routeAddress() before opening anything.
        Intent(Intent.ACTION_VIEW, Uri.parse(prepared.url)).apply {
            component = android.content.ComponentName(
                activity.packageName, EXPORTED_BROWSER_ALIAS,
            )
            addCategory(ROUTE_CATEGORY)
        }

    /**
     * Request pinning after the app has shown the exact [Prepared.url] and the user has confirmed.
     * Run [executor] off the main thread: Android documents that requestPinShortcut may take
     * several seconds. A true platform result means only that a request was accepted. To report a
     * completed pin, provide a PendingIntent sender targeting an unexported manifest receiver and
     * report its callback separately.
     */
    internal fun requestPin(
        activity: Activity,
        prepared: Prepared,
        userConfirmedExactAddress: Boolean,
        executor: Executor,
        resultIntentSender: IntentSender? = null,
        onResult: (PinResult) -> Unit,
    ) {
        if (!userConfirmedExactAddress) {
            onResult(PinResult.NOT_CONFIRMED)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onResult(PinResult.API_UNSUPPORTED)
            return
        }
        executor.execute {
            val outcome = try {
                requestPinOnApi26(activity, prepared, resultIntentSender)
            } catch (_: Exception) {
                PinResult.REQUEST_FAILED
            }
            activity.runOnUiThread { onResult(outcome) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestPinOnApi26(
        activity: Activity,
        prepared: Prepared,
        resultIntentSender: IntentSender?,
    ): PinResult {
        val manager = activity.getSystemService(ShortcutManager::class.java)
            ?: return PinResult.LAUNCHER_UNSUPPORTED
        if (!manager.isRequestPinShortcutSupported) return PinResult.LAUNCHER_UNSUPPORTED

        val id = "web-" + MessageDigest.getInstance("SHA-256").digest(prepared.url.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val info = ShortcutInfo.Builder(activity, id)
            .setShortLabel(prepared.label.take(40))
            .setIntent(targetIntent(activity, prepared))
            .setIcon(Icon.createWithResource(activity, R.mipmap.ic_launcher))
            .build() // No page-title or favicon metadata.
        return if (manager.requestPinShortcut(info, resultIntentSender)) {
            PinResult.REQUEST_ACCEPTED_AWAITING_LAUNCHER
        } else {
            PinResult.REQUEST_REJECTED
        }
    }

    private fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        val octets = host.split('.')
        if (octets.size == 4 && octets.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            val values = octets.mapNotNull { it.toIntOrNull() }
            return values.size == 4 && (values[0] == 127 || values.all { it == 0 })
        }
        return false
    }

    private val sensitiveSegments = setOf(
        "login", "log-in", "log_in", "logout", "sign-in", "signin", "sign_in", "signout", "sign_out",
        "auth", "oauth", "authorize", "authorization", "callback", "sso", "account", "accounts",
        "session", "sessions", "password", "reset", "checkout", "payment", "payments", "token", "tokens",
    )

    private fun isSensitiveRoute(rawPath: String): Boolean {
        var path = rawPath
        repeat(2) {
            path = runCatching { URLDecoder.decode(path, StandardCharsets.UTF_8.name()) }.getOrDefault(path)
        }
        if (';' in path || path.any(Char::isISOControl)) return true
        return path.split('/').any { segment ->
            val normalized = segment.lowercase(Locale.ROOT)
            normalized in sensitiveSegments || normalized.split(Regex("[^a-z0-9_-]+")).any { it in sensitiveSegments }
        }
    }
}
