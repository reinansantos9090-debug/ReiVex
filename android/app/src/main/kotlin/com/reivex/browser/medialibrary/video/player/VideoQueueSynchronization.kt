package com.reivex.browser.medialibrary.video.player

internal enum class VideoQueueUpdate { KEEP, ADD, REPLACE }

/** Keep the active decoder when local inventory republishes the same items or adds queue items. */
internal fun videoQueueUpdate(existingUris: List<String>, requestedUris: List<String>): VideoQueueUpdate {
    if (existingUris == requestedUris) return VideoQueueUpdate.KEEP
    var requestedIndex = 0
    for (existingUri in existingUris) {
        while (requestedIndex < requestedUris.size && requestedUris[requestedIndex] != existingUri) {
            requestedIndex++
        }
        if (requestedIndex == requestedUris.size) return VideoQueueUpdate.REPLACE
        requestedIndex++
    }
    if (requestedUris.size > existingUris.size) return VideoQueueUpdate.ADD
    return VideoQueueUpdate.REPLACE
}
