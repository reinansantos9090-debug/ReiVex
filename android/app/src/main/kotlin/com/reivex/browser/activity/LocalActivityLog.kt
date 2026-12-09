package com.reivex.browser.activity

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Best-effort timeline entries must not change the outcome of a domain operation. */
internal object LocalActivityLog {
    private data class Pending(val app: Context, val event: ActivityEvent)
    // History is auxiliary. Bound pending work rather than accumulating one coroutine per event.
    private val pending = Channel<Pending>(capacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    init {
        writer.launch {
            for (entry in pending) {
                try {
                    ActivityRepository.get(entry.app).record(entry.event)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Never fail a primary operation for an auxiliary history write.
                    // Do not log event contents, URLs or exception details.
                }
            }
        }
    }

    fun record(context: Context, kind: ActivityKind, title: String) {
        pending.trySend(Pending(context.applicationContext, ActivityEvent(UUID.randomUUID().toString(), kind, title)))
    }
}
