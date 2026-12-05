package com.reivex.browser.downloads

/** Pure normal-browser toolbar layout policy. Storage and UI remain caller-owned. */
internal object BrowserToolbarCustomization {
    const val STORAGE_KEY = "normal_toolbar_layout_v1"
    const val FORMAT_VERSION = 1

    /** Stable IDs for the existing bottom bar; the final action keeps its current contextual behavior. */
    enum class Action(val id: String, val mandatory: Boolean = false) {
        BACK("back", mandatory = true),
        FORWARD("forward"),
        HOME("home"),
        TABS("tabs"),
        PRIMARY("primary"),
    }

    data class Layout internal constructor(val visible: List<Action>) {
        val hidden: List<Action> get() = Action.entries.filterNot(visible::contains)
    }

    /** The existing bar's exact default: Back, Forward, Home, Tabs, contextual action. */
    val defaultLayout = Layout(listOf(Action.BACK, Action.FORWARD, Action.HOME, Action.TABS, Action.PRIMARY))

    /**
     * Normalize a versioned persisted ID list. Missing, malformed, or unknown-version data resets
     * to today's layout. Unknown IDs and duplicates are discarded; Back is always restored first.
     */
    fun decode(raw: String?): Layout {
        if (raw == null || raw.length > MAX_ENCODED_LENGTH) return defaultLayout
        val separator = raw.indexOf('|')
        if (separator < 1 || raw.substring(0, separator).toIntOrNull() != FORMAT_VERSION) return defaultLayout
        val ids = raw.substring(separator + 1).split(',')
        val actionsById = Action.entries.associateBy(Action::id)
        if (ids.none(actionsById::containsKey)) return defaultLayout
        val normalized = buildList {
            add(Action.BACK)
            ids.asSequence()
                .take(MAX_INPUT_IDS)
                .mapNotNull(actionsById::get)
                .filterNot { it == Action.BACK || it in this }
                .forEach(::add)
        }
        return Layout(normalized)
    }

    /** Canonical persisted representation, useful for normalizing older or manually edited data. */
    fun encode(layout: Layout): String = "$FORMAT_VERSION|" + layout.visible
        .filter { it != Action.BACK }
        .distinct()
        .take(Action.entries.size - 1)
        .let { (listOf(Action.BACK) + it).joinToString(",") { action -> action.id } }

    /** Build a bounded layout from an ordered action choice; Back remains mandatory. */
    fun layout(ordered: List<Action>): Layout = Layout(
        listOf(Action.BACK) + ordered.filter { it != Action.BACK }.distinct().take(Action.entries.size - 1)
    )

    /** One-tap reset target. */
    fun reset(): Layout = defaultLayout

    private const val MAX_ENCODED_LENGTH = 128
    private const val MAX_INPUT_IDS = 16
}
