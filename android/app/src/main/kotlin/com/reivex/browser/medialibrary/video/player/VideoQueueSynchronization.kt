package com.reivex.browser.medialibrary.video.player

import androidx.media3.common.MediaItem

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

/**
 * Returns queue indices whose local subtitle sources changed while the video URI stayed the same.
 * URI equality alone is not enough to decide that an existing MediaItem can be kept.
 */
internal fun subtitleConfigurationUpdateIndices(
    existing: List<MediaItem>,
    requested: List<MediaItem>,
): List<Int> = requested.indices.filter { index ->
    val oldConfiguration = existing.getOrNull(index)?.localConfiguration ?: return@filter false
    val newConfiguration = requested[index].localConfiguration ?: return@filter false
    oldConfiguration.uri == newConfiguration.uri &&
        oldConfiguration.subtitleConfigurations != newConfiguration.subtitleConfigurations
}
