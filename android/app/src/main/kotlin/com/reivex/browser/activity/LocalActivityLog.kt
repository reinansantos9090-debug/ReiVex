package com.reivex.browser.activity

import android.content.Context
import android.database.SQLException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Best-effort timeline entries must not change the outcome of a domain operation. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal object LocalActivityLog {
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun record(context: Context, kind: ActivityKind, title: String) {
        val app = context.applicationContext
        val event = ActivityEvent(UUID.randomUUID().toString(), kind, title)
        writer.launch {
            try {
                ActivityRepository.get(app).record(event)
            } catch (_: SQLException) {
                // The primary operation has already persisted; do not fail it for a timeline error.
            }
        }
    }
}
