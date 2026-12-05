package com.reivex.browser.downloads

import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID

/** Bounded frame-step policy for explicit WebView view-scroll; it performs no scrolling itself. */
internal class BrowserAutoScroll {
    enum class State { STOPPED, RUNNING, PAUSED }

    enum class StopReason {
        USER_STOP,
        USER_TOUCH,
        DOCUMENT_NAVIGATION,
        TAB_CHANGED,
        PROFILE_CHANGED,
        PRIVATE_MODE,
        NOT_DEFAULT_PROFILE,
        FULLSCREEN,
        NOT_VISIBLE,
        LIFECYCLE_PAUSED,
        DISPOSED,
        END_OF_PAGE,
        INVALID_STATE,
        INVALID_SPEED,
        INVALID_DENSITY,
    }

    data class Context(
        val tabId: String,
        val profileId: String,
        val navigationEpoch: Long,
        val visible: Boolean,
        val resumed: Boolean,
        val privateMode: Boolean,
        val fullscreen: Boolean,
        val scrollY: Int,
        val maxScrollY: Int,
    )

    companion object {
        const val MIN_SPEED_DP_PER_SECOND = 10
        const val MAX_SPEED_DP_PER_SECOND = 240
        const val MAX_FRAME_DELTA_MS = 100L
        private const val MIN_DENSITY = 0.5f
        private const val MAX_DENSITY = 8f
    }

    var state: State = State.STOPPED
        private set
    var lastStopReason: StopReason? = null
        private set
    var speedDpPerSecond: Int = MIN_SPEED_DP_PER_SECOND
        private set

    private data class Stamp(val tabId: String, val profileId: String, val navigationEpoch: Long)

    private var stamp: Stamp? = null
    private var pixelsPerSecond = 0.0
    private var fractionalPixels = 0.0

    /** Start only from a visible, resumed, non-private default-profile page that can scroll. */
    fun start(speedDpPerSecond: Int, density: Float, context: Context): Boolean {
        stop(StopReason.USER_STOP)
        if (speedDpPerSecond !in MIN_SPEED_DP_PER_SECOND..MAX_SPEED_DP_PER_SECOND) {
            stop(StopReason.INVALID_SPEED)
            return false
        }
        if (!density.isFinite() || density !in MIN_DENSITY..MAX_DENSITY) {
            stop(StopReason.INVALID_DENSITY)
            return false
        }
        val invalid = invalidContext(context)
        if (invalid != null) {
            stop(invalid)
            return false
        }
        if (context.maxScrollY <= context.scrollY) {
            stop(StopReason.END_OF_PAGE)
            return false
        }
        this.speedDpPerSecond = speedDpPerSecond
        pixelsPerSecond = speedDpPerSecond.toDouble() * density.toDouble()
        stamp = Stamp(context.tabId, context.profileId, context.navigationEpoch)
        fractionalPixels = 0.0
        lastStopReason = null
        state = State.RUNNING
        return true
    }

    /** Pause is explicit and holds the same page stamp; lifecycle pauses should call stop instead. */
    fun pause(): Boolean {
        if (state != State.RUNNING) return false
        state = State.PAUSED
        fractionalPixels = 0.0
        return true
    }

    /** Resume only on the exact page that was paused and while all run guards remain true. */
    fun resume(context: Context): Boolean {
        if (state != State.PAUSED) return false
        val stale = staleReason(context)
        if (stale != null) {
            stop(stale)
            return false
        }
        val invalid = invalidContext(context)
        if (invalid != null) {
            stop(invalid)
            return false
        }
        if (context.maxScrollY <= context.scrollY) {
            stop(StopReason.END_OF_PAGE)
            return false
        }
        state = State.RUNNING
        return true
    }

    /**
     * Return a positive pixel delta for the caller to apply with WebView.scrollBy(0, delta).
     * Invalid/stale state stops immediately. Long frame gaps are capped to avoid catch-up jumps.
     */
    fun advanceFrame(frameDeltaMs: Long, context: Context): Int {
        if (state != State.RUNNING) return 0
        val stale = staleReason(context)
        if (stale != null) {
            stop(stale)
            return 0
        }
        val invalid = invalidContext(context)
        if (invalid != null) {
            stop(invalid)
            return 0
        }
        val remaining = context.maxScrollY - context.scrollY
        if (remaining <= 0) {
            stop(StopReason.END_OF_PAGE)
            return 0
        }
        val elapsedMs = frameDeltaMs.coerceIn(0L, MAX_FRAME_DELTA_MS)
        if (elapsedMs == 0L) return 0

        fractionalPixels += pixelsPerSecond * elapsedMs.toDouble() / 1000.0
        val requested = fractionalPixels.toInt()
        fractionalPixels -= requested.toDouble()
        if (requested <= 0) return 0
        if (requested >= remaining) {
            stop(StopReason.END_OF_PAGE)
            return remaining
        }
        return requested
    }

    /** User touch, navigation, visibility changes, and disposal should call this synchronously. */
    fun stop(reason: StopReason = StopReason.USER_STOP) {
        state = State.STOPPED
        lastStopReason = reason
        stamp = null
        pixelsPerSecond = 0.0
        fractionalPixels = 0.0
    }

    private fun staleReason(context: Context): StopReason? {
        val current = stamp ?: return StopReason.INVALID_STATE
        return when {
            current.tabId != context.tabId -> StopReason.TAB_CHANGED
            current.profileId != context.profileId -> StopReason.PROFILE_CHANGED
            current.navigationEpoch != context.navigationEpoch -> StopReason.DOCUMENT_NAVIGATION
            else -> null
        }
    }

    private fun invalidContext(context: Context): StopReason? = when {
        context.tabId.isBlank() || context.profileId.isBlank() || context.navigationEpoch < 0 ||
            context.scrollY < 0 || context.maxScrollY < context.scrollY -> StopReason.INVALID_STATE
        context.privateMode -> StopReason.PRIVATE_MODE
        context.profileId != DEFAULT_BROWSER_PROFILE_ID -> StopReason.NOT_DEFAULT_PROFILE
        context.fullscreen -> StopReason.FULLSCREEN
        !context.visible -> StopReason.NOT_VISIBLE
        !context.resumed -> StopReason.LIFECYCLE_PAUSED
        else -> null
    }
}
