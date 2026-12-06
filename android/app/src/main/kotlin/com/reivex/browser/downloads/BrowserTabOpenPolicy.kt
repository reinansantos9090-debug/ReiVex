package com.reivex.browser.downloads

/** No request headers, source URLs, or WebView references are copied into the plan. */
internal data class BrowserTabOpenContext(
    val activeTabId: String,
    val profileId: String,
    val navigationEpoch: Int,
    val tabIds: List<String>,
)

internal data class BrowserTabBackgroundPlan(
    val context: BrowserTabOpenContext,
    val destinationAddress: String,
)

internal object BrowserTabOpenPolicy {
    fun backgroundLink(
        linkAddress: String?,
        context: BrowserTabOpenContext,
        privateMode: Boolean,
        userGesture: Boolean,
    ): BrowserTabBackgroundPlan? {
        if (privateMode || !userGesture || context.profileId.isBlank() ||
            context.activeTabId !in context.tabIds || context.tabIds.size >= MAX_NORMAL_BROWSER_TABS ||
            context.tabIds.any(String::isBlank) || context.tabIds.distinct().size != context.tabIds.size
        ) return null
        val address = linkAddress?.let(BrowserNavigationUxPolicy::linkTarget) ?: return null
        return BrowserTabBackgroundPlan(context.copy(tabIds = context.tabIds.toList()), address)
    }

    fun resolve(
        plan: BrowserTabBackgroundPlan,
        current: BrowserTabOpenContext,
        privateMode: Boolean,
        userGesture: Boolean,
    ): String? = plan.destinationAddress.takeIf {
        current == plan.context && backgroundLink(it, current, privateMode, userGesture) == plan
    }
}
