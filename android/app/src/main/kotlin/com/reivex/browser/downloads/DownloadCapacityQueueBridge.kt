package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File

private const val CAPACITY_HOLD_KEY = "storageCapacityHoldV1"

internal fun knownCapacityBinding(row: JSONObject): DownloadStorageCapacityHold.Binding? {
    if (row.optBoolean("hls") || row.optBoolean("adaptiveDash") || row.hasVerifiedMetalinkOutput()) return null
    val generation = row.optLong("generation").takeIf { it >= 0L } ?: return null
    val destination = row.optString("destination")
    val transfer = row.optString("transferUri")
    val volume = if (transfer.isBlank()) DownloadStorageCapacityHold.Volume.PRIVATE else {
        val uri = Uri.parse(transfer)
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY ||
            uri.pathSegments.firstOrNull() != "external_primary" || destination.isNotBlank()
        ) return null
        DownloadStorageCapacityHold.Volume.EXPLICIT_PRIMARY
    }
    val fingerprint = DownloadStore.digest((destination + "\u0000" + transfer).toByteArray())
    return DownloadStorageCapacityHold.Binding(generation, volume, fingerprint)
}

internal fun JSONObject.capacityQueueHold(): DownloadStorageCapacityHold? {
    val saved = optJSONObject(CAPACITY_HOLD_KEY) ?: return null
    val binding = knownCapacityBinding(this) ?: return null
    if (binding.generation != saved.optLong("generation", -1L) ||
        binding.volume.name != saved.optString("volume") ||
        binding.destinationKey != saved.optString("destinationKey")
    ) return null
    return runCatching {
        DownloadStorageCapacityHold(binding, saved.getLong("requiredFree"), saved.getLong("nextCheck"))
    }.getOrNull()
}

internal fun JSONObject.setCapacityQueueHold(hold: DownloadStorageCapacityHold?) {
    if (hold == null) remove(CAPACITY_HOLD_KEY)
    else put(CAPACITY_HOLD_KEY, JSONObject()
        .put("generation", hold.binding.generation)
        .put("volume", hold.binding.volume.name)
        .put("destinationKey", hold.binding.destinationKey)
        .put("requiredFree", hold.requiredFreeBytes)
        .put("nextCheck", hold.nextCheckAtMillis))
}

internal fun readKnownTransferFreeSpace(context: Context, volume: DownloadStorageCapacityHold.Volume): Long? {
    val dir = when (volume) {
        DownloadStorageCapacityHold.Volume.PRIVATE -> File(context.filesDir, NATIVE_DOWNLOADS_DIRECTORY)
        DownloadStorageCapacityHold.Volume.EXPLICIT_PRIMARY ->
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    }
    return runCatching { StatFs(dir.path).availableBytes.takeIf { it >= 0 } }.getOrNull()
}

/** Recheck due holds once per real volume, before any HTTP transfer is claimed. */
internal fun refreshDownloadCapacityHolds(
    store: DownloadStore,
    items: List<DownloadItem>,
    now: Long,
    readFree: (DownloadStorageCapacityHold.Volume) -> Long?,
): List<DownloadItem> {
    val due = items.filter { it.state in setOf("QUEUED", "WAITING") && it.json.capacityQueueHold()?.delayUntilCheck(now) == 0L }
    if (due.isEmpty()) return items
    val readings = mutableMapOf<DownloadStorageCapacityHold.Volume, Long?>()
    val replacements = due.associate { item ->
        val hold = checkNotNull(item.json.capacityQueueHold())
        val next = hold.afterCheck(now, if (hold.binding.volume in readings) readings[hold.binding.volume]
            else readFree(hold.binding.volume).also { readings[hold.binding.volume] = it })
        item.id to store.mutateTransferIfPresent(item.id) { row ->
            if (row.optString("state") in setOf("QUEUED", "WAITING") && row.capacityQueueHold() == hold) {
                row.setCapacityQueueHold(next)
                if (next == null) row.put("message", "")
            }
        }
    }
    return items.mapNotNull { if (it.id in replacements) replacements[it.id] else it }
}
