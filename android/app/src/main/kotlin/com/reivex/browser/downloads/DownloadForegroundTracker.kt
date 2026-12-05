package com.reivex.browser.downloads

import android.app.Activity
import java.util.WeakHashMap

/** Tracks ReiVex activities from application lifecycle callbacks, without querying usage data. */
internal object DownloadForegroundTracker {
    private val started = WeakHashMap<Activity, Unit>()

    @Synchronized fun onStarted(activity: Activity) {
        started[activity] = Unit
    }

    @Synchronized fun onStopped(activity: Activity) {
        started.remove(activity)
    }

    @get:Synchronized
    val isForeground: Boolean get() = started.isNotEmpty()
}
