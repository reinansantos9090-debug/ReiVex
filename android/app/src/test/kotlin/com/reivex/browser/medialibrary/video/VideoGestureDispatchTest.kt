package com.reivex.browser.medialibrary.video

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoGestureDispatchTest {
    @Test
    fun parentDeliversTapToPlayerWithoutMedia3ControlsInBothOrientations() {
        verifyTap(width = 360, height = 760)
        verifyTap(width = 760, height = 360)
    }

    private fun verifyTap(width: Int, height: Int) {
        val context = RuntimeEnvironment.getApplication()
        var taps = 0
        val player = VideoGesturePlayerView(context, callbacks = VideoGestureCallbacks(onTap = { taps++ }))
        player.useController = false
        val parent = FrameLayout(context)
        parent.addView(player, FrameLayout.LayoutParams(-1, -1))
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        parent.layout(0, 0, width, height)
        val downTime = SystemClock.uptimeMillis()
        fun dispatch(action: Int, offset: Long) = MotionEvent.obtain(
            downTime, downTime + offset, action, width / 2f, height / 2f, 0,
        ).let { event -> try { parent.dispatchTouchEvent(event) } finally { event.recycle() } }
        assertTrue(dispatch(MotionEvent.ACTION_DOWN, 0))
        assertTrue(dispatch(MotionEvent.ACTION_UP, 20))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ViewConfiguration.getDoubleTapTimeout() + 40L))
        assertEquals(1, taps)
    }
}
