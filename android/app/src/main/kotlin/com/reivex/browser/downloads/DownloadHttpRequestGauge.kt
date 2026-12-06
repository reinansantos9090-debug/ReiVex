package com.reivex.browser.downloads

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-local count of active transfer GET request/response handles, not sockets or queue slots.
 * The gauge retains only a count, with no identities, samples, hosts or credentials.
 */
internal class DownloadHttpRequestGauge {
    private val requests = MutableStateFlow(0)

    val activeRequestCount: StateFlow<Int> = requests.asStateFlow()
    val activeRequests: Int get() = requests.value

    fun begin(): AutoCloseable {
        val closed = AtomicBoolean()
        val lease = AutoCloseable {
            if (closed.compareAndSet(false, true)) requests.update { it - 1 }
        }
        requests.update { it + 1 }
        return lease
    }
}
