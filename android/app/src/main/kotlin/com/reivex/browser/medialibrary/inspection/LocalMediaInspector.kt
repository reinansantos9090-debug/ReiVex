package com.reivex.browser.medialibrary.inspection

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract

/** Inspects one user-selected local SAF document. Call from a worker thread; it performs no writes. */
internal object LocalMediaInspector {
    data class Inspection(
        val containerMime: String?,
        val durationMs: Long?,
        val tracks: List<LocalMediaInspectionPolicy.Track>,
        val tracksTruncated: Boolean,
        val unreadableTrackCount: Int,
        val containerMetadataUnavailable: Boolean,
    )

    enum class Failure { INVALID_SELECTION, ACCESS_DENIED, NO_AUDIO_VIDEO_TRACKS, READ_FAILED }

    sealed interface Result {
        data class Success(val inspection: Inspection) : Result
        data class Failed(val reason: Failure) : Result
    }

    /** The caller must pass a URI returned by explicit user selection, never a file path or URL. */
    fun inspect(context: Context, uri: Uri): Result {
        if (!isSupportedSelectedUri(context, uri)) return Result.Failed(Failure.INVALID_SELECTION)
        if (!hasReadGrant(context, uri)) return Result.Failed(Failure.ACCESS_DENIED)

        val extractor = try {
            MediaExtractor()
        } catch (_: RuntimeException) {
            return Result.Failed(Failure.READ_FAILED)
        }
        var retriever: MediaMetadataRetriever? = null
        var outcome: Result = Result.Failed(Failure.READ_FAILED)
        try {
            val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
                ?: return Result.Failed(Failure.READ_FAILED)
            val containerMime = descriptor.use { asset ->
                val fd = asset.fileDescriptor
                val offset = asset.startOffset
                val length = asset.declaredLength
                if (length >= 0) extractor.setDataSource(fd, offset, length) else {
                    if (offset != 0L) return Result.Failed(Failure.READ_FAILED)
                    extractor.setDataSource(fd)
                }
                runCatching {
                    MediaMetadataRetriever().also { reader ->
                        retriever = reader
                        if (length >= 0) reader.setDataSource(fd, offset, length) else reader.setDataSource(fd)
                    }.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                }.getOrNull()
            }.let { LocalMediaInspectionPolicy.mime(it) }
                ?.takeIf { it.startsWith("audio/", true) || it.startsWith("video/", true) }

            val trackCount = extractor.trackCount.coerceAtLeast(0)
            val scanCount = minOf(trackCount, LocalMediaInspectionPolicy.MAX_TRACKS)
            val tracks = ArrayList<LocalMediaInspectionPolicy.Track>(scanCount)
            var unreadableTrackCount = 0
            for (index in 0 until scanCount) {
                val format = try {
                    extractor.getTrackFormat(index)
                } catch (_: Exception) {
                    unreadableTrackCount++
                    continue
                }
                val mime = runCatching { format.getString(MediaFormat.KEY_MIME) }.getOrNull()
                if (mime == null) {
                    unreadableTrackCount++
                    continue
                }
                val type = mime.substringBefore('/').lowercase()
                if (type != "audio" && type != "video") continue
                val track = LocalMediaInspectionPolicy.track(
                    index = index,
                    rawMime = mime,
                    width = if (type == "video") intOrNull(format, MediaFormat.KEY_WIDTH) else null,
                    height = if (type == "video") intOrNull(format, MediaFormat.KEY_HEIGHT) else null,
                    durationUs = longOrNull(format, MediaFormat.KEY_DURATION),
                    channels = if (type == "audio") intOrNull(format, MediaFormat.KEY_CHANNEL_COUNT) else null,
                    sampleRateHz = if (type == "audio") intOrNull(format, MediaFormat.KEY_SAMPLE_RATE) else null,
                    bitrateBps = intOrNull(format, MediaFormat.KEY_BIT_RATE),
                    language = runCatching { format.getString(MediaFormat.KEY_LANGUAGE) }.getOrNull(),
                    frameRate = if (type == "video") numberOrNull(format, MediaFormat.KEY_FRAME_RATE) else null,
                    colorTransfer = if (type == "video") intOrNull(format, MediaFormat.KEY_COLOR_TRANSFER) else null,
                )
                if (track == null) unreadableTrackCount++ else tracks += track
            }
            if (tracks.isEmpty()) {
                outcome = Result.Failed(if (unreadableTrackCount > 0) Failure.READ_FAILED else Failure.NO_AUDIO_VIDEO_TRACKS)
            } else {
                val metadataDuration = retriever?.let { instance ->
                    runCatching {
                        instance.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    }.getOrNull()
                }
                outcome = Result.Success(
                    Inspection(
                        containerMime = containerMime,
                        durationMs = LocalMediaInspectionPolicy.durationMs(metadataDuration, tracks),
                        tracks = LocalMediaInspectionPolicy.boundedTracks(tracks),
                        tracksTruncated = trackCount > LocalMediaInspectionPolicy.MAX_TRACKS,
                        unreadableTrackCount = unreadableTrackCount,
                        containerMetadataUnavailable = containerMime == null,
                    ),
                )
            }
        } catch (_: SecurityException) {
            outcome = Result.Failed(Failure.ACCESS_DENIED)
        } catch (_: Exception) {
            outcome = Result.Failed(Failure.READ_FAILED)
        } finally {
            val extractorReleased = runCatching { extractor.release() }.isSuccess
            val retrieverReleased = runCatching { retriever?.release() }.isSuccess
            if (!extractorReleased || !retrieverReleased) outcome = Result.Failed(Failure.READ_FAILED)
        }
        return outcome
    }

    private fun isSupportedSelectedUri(context: Context, uri: Uri): Boolean {
        val documentUri = runCatching { DocumentsContract.isDocumentUri(context, uri) }.getOrDefault(false)
        return LocalMediaInspectionPolicy.isLocalDocumentUri(
            scheme = uri.scheme,
            authority = uri.authority,
            hasQuery = uri.query != null,
            hasFragment = uri.fragment != null,
            isDocumentUri = documentUri,
        )
    }

    private fun hasReadGrant(context: Context, uri: Uri): Boolean {
        val persisted = runCatching {
            context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        }.getOrDefault(false)
        if (persisted) return true
        return context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun intOrNull(format: MediaFormat, key: String): Int? = runCatching {
        format.getInteger(key).takeIf { it > 0 }
    }.getOrNull()

    // Extractors normally report integer FPS; some containers expose a fractional value.
    // Do not estimate FPS from duration, bitrate or sample count.
    private fun numberOrNull(format: MediaFormat, key: String): Double? =
        runCatching { format.getInteger(key).toDouble() }.getOrNull()
            ?: runCatching { format.getFloat(key).toDouble() }.getOrNull()

    private fun longOrNull(format: MediaFormat, key: String): Long? = runCatching {
        format.getLong(key).takeIf { it > 0L }
    }.getOrNull()
}
