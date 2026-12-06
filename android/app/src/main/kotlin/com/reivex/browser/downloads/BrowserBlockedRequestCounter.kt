package com.reivex.browser.downloads

/** Opaque identity for one normal-tab main-frame load. It contains no URL or page metadata. */
internal data class BrowserBlockedLoadToken internal constructor(
    val tabId: String,
    val generation: Long,
)

/**
 * In-memory count of network block decisions for the selected normal tab's current load.
 * Callers must record only after a blocker decision actually prevents a network request.
 */
internal class BrowserBlockedRequestCounter(
    private val maxTrackedTabs: Int = 24,
    private val countLimit: Int = Int.MAX_VALUE,
) {
    private data class LoadCount(val token: BrowserBlockedLoadToken, var count: Int)

    private val lock = Any()
    private val loads = LinkedHashMap<String, LoadCount>()
    private var activeTabId: String? = null
    private var generation = 0L

    init {
        require(maxTrackedTabs > 0)
        require(countLimit > 0)
    }

    /** Set to null while private browsing is visible so late normal-tab callbacks are ignored. */
    fun activate(tabId: String?, privateMode: Boolean = false) = synchronized(lock) {
        activeTabId = tabId?.takeIf { !privateMode && it.isNotBlank() }
    }

    /** Starts a new normal-tab load and resets its count. Private browsing receives no token. */
    fun beginLoad(tabId: String?, privateMode: Boolean = false): BrowserBlockedLoadToken? = synchronized(lock) {
        if (privateMode) return@synchronized null
        val id = tabId?.takeIf(String::isNotBlank) ?: return@synchronized null
        if (activeTabId != id) return@synchronized null
        generation = if (generation == Long.MAX_VALUE) 1L else generation + 1L
        val token = BrowserBlockedLoadToken(id, generation)
        loads.remove(id)
        loads[id] = LoadCount(token, 0)
        while (loads.size > maxTrackedTabs) loads.remove(loads.keys.first())
        token
    }

    /**
     * Records one confidently blocked network decision. Cosmetic hiding and mere rule matches
     * must not be recorded. Returns false for stale, inactive, private, or allowed events.
     */
    fun record(token: BrowserBlockedLoadToken?, blocked: Boolean): Boolean {
        if (!blocked || token == null) return false
        return synchronized(lock) {
            if (activeTabId != token.tabId) return@synchronized false
            val load = loads[token.tabId] ?: return@synchronized false
            if (load.token != token || load.count >= countLimit) return@synchronized false
            load.count += 1
            true
        }
    }

    /** Read only for the active tab's current load; safe to poll from UI at page/menu events. */
    fun count(token: BrowserBlockedLoadToken?): Int = synchronized(lock) {
        if (token == null || activeTabId != token.tabId) return@synchronized 0
        loads[token.tabId]?.takeIf { it.token == token }?.count ?: 0
    }

    fun forgetTab(tabId: String) = synchronized(lock) {
        loads.remove(tabId)
        if (activeTabId == tabId) activeTabId = null
    }
}
