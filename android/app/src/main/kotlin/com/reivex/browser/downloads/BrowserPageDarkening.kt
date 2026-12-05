package com.reivex.browser.downloads

import android.content.Context
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/** Per-WebView algorithmic darkening policy; this never changes the app/Compose chrome theme. */
internal object BrowserPageDarkening {
    const val PREF = "browser_page_darkening"

    fun modeFrom(raw: String?): Mode = Mode.entries.firstOrNull { it.name == raw }
        ?: Mode.RESPECT_SITE_AND_SYSTEM

    enum class Mode {
        /** Let the WebView theme drive prefers-color-scheme and do not algorithmically darken pages. */
        RESPECT_SITE_AND_SYSTEM,

        /** Allow supported WebView algorithmic darkening; the site and WebView theme still control use. */
        ALLOW_ALGORITHMIC_DARKENING,
    }

    enum class Availability {
        AVAILABLE,
        PRIVATE_MODE,
        WEBVIEW_UNSUPPORTED,
        TARGET_SDK_UNSUPPORTED,
        API_UNAVAILABLE,
        APPLY_FAILED,
    }

    data class Policy(
        val selectedMode: Mode,
        val availability: Availability,
        val providerSupported: Boolean?,
        val targetSdkSupported: Boolean,
        /** null means the current provider/target cannot safely receive this setting. */
        val settingValue: Boolean?,
        val webViewThemeIsDark: Boolean?,
        /** True only when algorithmic darkening could run; site styles and opt-outs remain authoritative. */
        val algorithmicDarkeningMayRun: Boolean,
    )

    data class ApplyResult(val policy: Policy, val settingWasWritten: Boolean)

    /** Pure decision logic, independently testable without a WebView provider. */
    fun decide(
        mode: Mode,
        providerSupported: Boolean,
        targetSdk: Int,
        webViewThemeIsDark: Boolean,
        privateMode: Boolean = false,
    ): Policy {
        val targetSupported = targetSdk >= ANDROID_13_TARGET_SDK
        val availability = when {
            privateMode -> Availability.PRIVATE_MODE
            !providerSupported -> Availability.WEBVIEW_UNSUPPORTED
            !targetSupported -> Availability.TARGET_SDK_UNSUPPORTED
            else -> Availability.AVAILABLE
        }
        val setting = if (availability == Availability.AVAILABLE)
            mode == Mode.ALLOW_ALGORITHMIC_DARKENING else null
        return Policy(
            selectedMode = mode,
            availability = availability,
            providerSupported = if (privateMode) null else providerSupported,
            targetSdkSupported = targetSupported,
            settingValue = setting,
            webViewThemeIsDark = if (privateMode) null else webViewThemeIsDark,
            algorithmicDarkeningMayRun = setting == true && webViewThemeIsDark,
        )
    }

    /**
     * Apply only to the supplied WebView's WebSettings. The caller must not invoke this for a
     * private WebView. Runtime support is checked before every API call; legacy FORCE_DARK is never
     * used. No preference or profile data is read or written here.
     */
    fun apply(webView: WebView, mode: Mode, privateMode: Boolean = false): ApplyResult {
        if (privateMode) {
            return ApplyResult(
                decide(mode, providerSupported = false, targetSdk = 0, webViewThemeIsDark = false, privateMode = true),
                settingWasWritten = false,
            )
        }

        val policy = inspect(webView.context, mode)
        val setting = policy.settingValue ?: return ApplyResult(policy, settingWasWritten = false)
        return try {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, setting)
            ApplyResult(policy, settingWasWritten = true)
        } catch (_: UnsupportedOperationException) {
            ApplyResult(policy.copy(
                availability = Availability.WEBVIEW_UNSUPPORTED,
                providerSupported = false,
                settingValue = null,
                algorithmicDarkeningMayRun = false,
            ), settingWasWritten = false)
        } catch (_: LinkageError) {
            ApplyResult(policy.copy(
                availability = Availability.API_UNAVAILABLE,
                providerSupported = false,
                settingValue = null,
                algorithmicDarkeningMayRun = false,
            ), settingWasWritten = false)
        } catch (_: RuntimeException) {
            ApplyResult(policy.copy(
                availability = Availability.APPLY_FAILED,
                settingValue = null,
                algorithmicDarkeningMayRun = false,
            ), settingWasWritten = false)
        }
    }

    fun inspect(context: Context, mode: Mode): Policy {
        val targetSdk = context.applicationInfo.targetSdkVersion
        val themeIsDark = webViewThemeIsDark(context)
        val supported = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
        } catch (_: RuntimeException) {
            return Policy(mode, Availability.API_UNAVAILABLE, null, targetSdk >= ANDROID_13_TARGET_SDK,
                null, themeIsDark, false)
        } catch (_: LinkageError) {
            return Policy(mode, Availability.API_UNAVAILABLE, null, targetSdk >= ANDROID_13_TARGET_SDK,
                null, themeIsDark, false)
        }
        return decide(mode, supported, targetSdk, themeIsDark)
    }

    /** Read the Android theme used by this WebView, not Compose's chrome color scheme. */
    internal fun webViewThemeIsDark(context: Context): Boolean {
        val attributes = context.obtainStyledAttributes(intArrayOf(android.R.attr.isLightTheme))
        return try {
            // WebView treats an omitted isLightTheme attribute as light for prefers-color-scheme.
            attributes.hasValue(0) && !attributes.getBoolean(0, true)
        } finally {
            attributes.recycle()
        }
    }

    private const val ANDROID_13_TARGET_SDK = 33
}
