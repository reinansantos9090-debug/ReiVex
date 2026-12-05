package com.reivex.browser.downloads

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Pure gate for a user-confirmed normal-tab duplicate; no WebView state or requests are copied. */
internal object BrowserTabDuplicationPolicy {
    const val MAX_ID_LENGTH = 128

    data class Context(
        val activeTabId: String,
        val profileId: String,
        val navigationEpoch: Int,
        val tabIds: List<String>,
        val privateMode: Boolean = false,
        val profileAvailable: Boolean = true,
    )

    data class Source(
        val tabId: String,
        val profileId: String,
        val navigationEpoch: Int,
        val currentAddress: String,
        val isBlankLocalHome: Boolean,
        val hasRequestHeaders: Boolean,
        val desktop: Boolean,
        val desktopOverride: Boolean?,
    )

    sealed interface Destination {
        data object BlankLocalHome : Destination
        data class SecurePage(val address: String) : Destination
    }

    data class Plan internal constructor(
        val expectedContext: Context,
        val sourceTabId: String,
        val destination: Destination,
        val desktop: Boolean,
        val desktopOverride: Boolean?,
    )

    /** Prepare only after a deliberate user action; source must be the current active live tab. */
    fun prepare(source: Source, context: Context, explicitUserChoice: Boolean): Plan? {
        if (!explicitUserChoice || !validContext(context) || source.tabId != context.activeTabId ||
            source.profileId != context.profileId || source.navigationEpoch != context.navigationEpoch ||
            !validId(source.tabId) || !validId(source.profileId)
        ) return null

        val destination = if (source.isBlankLocalHome) {
            if (source.currentAddress.isNotEmpty()) return null
            Destination.BlankLocalHome
        } else {
            if (source.hasRequestHeaders) return null
            val address = safeDuplicateAddress(source.currentAddress) ?: return null
            Destination.SecurePage(address)
        }
        return Plan(
            expectedContext = context.copy(tabIds = context.tabIds.toList()),
            sourceTabId = source.tabId,
            destination = destination,
            desktop = source.desktop,
            desktopOverride = source.desktopOverride,
        )
    }

    /** Recheck identity, profile, navigation epoch and capacity immediately before adding the tab. */
    fun resolve(plan: Plan, current: Context, explicitUserChoice: Boolean): Plan? {
        if (!explicitUserChoice || current != plan.expectedContext || !validContext(current) ||
            plan.sourceTabId != current.activeTabId || plan.sourceTabId !in current.tabIds ||
            !validId(plan.sourceTabId)
        ) return null
        val destinationIsSafe = when (val destination = plan.destination) {
            Destination.BlankLocalHome -> true
            is Destination.SecurePage -> safeDuplicateAddress(destination.address) == destination.address
        }
        return plan.takeIf { destinationIsSafe }
    }

    private fun validContext(context: Context): Boolean =
        !context.privateMode && context.profileAvailable && validId(context.activeTabId) &&
            validId(context.profileId) && context.navigationEpoch >= 0 &&
            context.tabIds.size < MAX_NORMAL_BROWSER_TABS &&
            context.tabIds.all(::validId) && context.tabIds.distinct().size == context.tabIds.size &&
            context.activeTabId in context.tabIds

    private fun validId(value: String): Boolean = value.isNotBlank() && value.length <= MAX_ID_LENGTH &&
        value.none(Char::isISOControl)

    /** Refuse rather than strip query, fragment, userinfo, or normalize a URL into a different page. */
    private fun safeDuplicateAddress(raw: String): String? {
        if (raw.length !in 1..8192 || raw.any(Char::isISOControl)) return null
        val safe = BrowserPrivacyPolicy.restorableAddress(raw, hasExternalHeaders = false) ?: return null
        if (safe != raw) return null
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.rawQuery != null ||
            parsed.rawFragment != null || parsed.rawUserInfo != null ||
            (parsed.port != -1 && parsed.port !in 1..65535) ||
            parsed.normalize().toASCIIString() != raw || BrowserPrivacyPolicy.secureOrigin(raw) == null
        ) return null
        if (';' in parsed.rawPath.orEmpty()) return null

        val pathSegments = parsed.rawPath.orEmpty().split('/').filter(String::isNotEmpty).map { segment ->
            runCatching { URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8.name()) }
                .getOrNull() ?: return null
        }
        if (pathSegments.any { segment ->
                segment.any { it.isISOControl() || it == '/' || it == '\\' || it == ';' } ||
                    segment.lowercase(Locale.ROOT) in SENSITIVE_PATH_SEGMENTS ||
                    OPAQUE_PATH_SEGMENT.matches(segment)
            }) return null

        val candidate = BrowserNavigationUxPolicy.closedNormalTabTarget(
            committedAddress = raw,
            homeAddress = null,
            hasExternalHeaders = false,
            desktop = false,
        ) ?: return null
        return raw.takeIf { candidate.address == raw }
    }

    private val SENSITIVE_PATH_SEGMENTS = setOf(
        "auth", "authorize", "callback", "credential", "login", "logout", "oauth", "password",
        "reset", "session", "signin", "sign-in", "signature", "signed", "token", "verify",
    )
    private val OPAQUE_PATH_SEGMENT = Regex("(?i)(?:[a-f0-9]{24,}|[a-z0-9_-]{24,}|eyJ[a-z0-9_-]{16,})")
}
