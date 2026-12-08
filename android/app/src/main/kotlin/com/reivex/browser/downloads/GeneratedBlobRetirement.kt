package com.reivex.browser.downloads

/** Main-thread retirement. Only the original handle owns its cleanup. */
internal class GeneratedBlobRetirement<T : Any>(
    private val post: (() -> Unit) -> Unit,
    private val cleanup: (T) -> Unit,
) {
    private val retired = LinkedHashSet<T>()
    val size: Int get() = retired.size

    fun retire(value: T) {
        if (!retired.add(value)) return
        post {
            if (retired.remove(value)) cleanup(value)
        }
    }

    fun forget(matches: (T) -> Boolean) {
        retired.removeAll(matches)
    }
}
