package com.reivex.browser.downloads

/** Pure destination policy for an opt-in horizontal gesture on a dedicated toolbar surface. */
internal object BrowserToolbarSwipePolicy {
    const val DEFAULT_MIN_DISTANCE_PX = 72f
    const val DEFAULT_HORIZONTAL_DOMINANCE = 1.5f
    private const val MAX_TABS = 200
    private const val MAX_ID_LENGTH = 256

    enum class Rejection {
        DISABLED, PRIVATE_PROFILE, STALE_SNAPSHOT, INVALID_TABS, ACTIVE_TAB_MISSING,
        BLOCKED_UI_STATE, NOT_INTENTIONAL, NO_ADJACENT_TAB,
    }

    data class Context(
        val enabled: Boolean,
        val normalProfile: Boolean,
        /** Stable tab IDs in the visual order captured when the gesture began. */
        val gestureStartOrder: List<String>,
        /** Current visual order; any change since gesture start cancels the gesture. */
        val currentOrder: List<String>,
        val activeTabId: String,
        val activeDrag: Boolean = false,
        val modalOpen: Boolean = false,
        val fullscreen: Boolean = false,
        val editableFieldFocused: Boolean = false,
        val minDistancePx: Float = DEFAULT_MIN_DISTANCE_PX,
        val horizontalDominance: Float = DEFAULT_HORIZONTAL_DOMINANCE,
    )

    data class Decision(val targetTabId: String? = null, val rejection: Rejection? = null) {
        val shouldSwitch: Boolean get() = targetTabId != null && rejection == null
    }

    /** dx/dy are total pointer displacement from down to up in pixels. */
    fun destination(context: Context, dx: Float, dy: Float): Decision {
        if (!context.enabled) return reject(Rejection.DISABLED)
        if (!context.normalProfile) return reject(Rejection.PRIVATE_PROFILE)
        if (!validOrder(context.gestureStartOrder) || !validOrder(context.currentOrder)) return reject(Rejection.INVALID_TABS)
        if (context.gestureStartOrder != context.currentOrder) return reject(Rejection.STALE_SNAPSHOT)
        if (context.activeTabId !in context.currentOrder) return reject(Rejection.ACTIVE_TAB_MISSING)
        if (context.activeDrag || context.modalOpen || context.fullscreen || context.editableFieldFocused) {
            return reject(Rejection.BLOCKED_UI_STATE)
        }
        if (!dx.isFinite() || !dy.isFinite() || !context.minDistancePx.isFinite() ||
            context.minDistancePx <= 0f || !context.horizontalDominance.isFinite() || context.horizontalDominance < 1f ||
            kotlin.math.abs(dx) < context.minDistancePx ||
            kotlin.math.abs(dx) < kotlin.math.abs(dy) * context.horizontalDominance) {
            return reject(Rejection.NOT_INTENTIONAL)
        }
        val activeIndex = context.currentOrder.indexOf(context.activeTabId)
        // Right swipe moves to the previous visual neighbor; left swipe moves to the next.
        val targetIndex = activeIndex + if (dx < 0f) 1 else -1
        val target = context.currentOrder.getOrNull(targetIndex) ?: return reject(Rejection.NO_ADJACENT_TAB)
        return Decision(targetTabId = target)
    }

    private fun validOrder(ids: List<String>): Boolean = ids.size <= MAX_TABS &&
        ids.all { it.isNotBlank() && it.length <= MAX_ID_LENGTH && it.none(Char::isISOControl) } &&
        ids.toSet().size == ids.size

    private fun reject(reason: Rejection) = Decision(rejection = reason)
}
