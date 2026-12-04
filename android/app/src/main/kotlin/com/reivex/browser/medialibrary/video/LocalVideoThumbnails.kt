package com.reivex.browser.medialibrary.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Bounded local previews. Never decode an original-size frame on older compatibility paths. */
internal object LocalVideoThumbnails {
    private const val EDGE = 320
    private val workers = Semaphore(2)
    private data class Cached(val image: Bitmap?, val expiresAt: Long)
    private val cache = object : LruCache<String, Cached>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Cached): Int = value.image?.allocationByteCount ?: 512
    }

    suspend fun read(context: Context, uri: Uri, sizeBytes: Long?): Bitmap? {
        if (Build.VERSION.SDK_INT < 27 || !LocalVideoCatalog.isLocalReadableUri(uri)) return null
        val key = "$uri|$sizeBytes"
        fun recent() = cache.get(key)?.takeIf { it.expiresAt >= android.os.SystemClock.elapsedRealtime() }
        recent()?.let { return it.image }
        return workers.withPermit {
            withContext(Dispatchers.IO) {
                recent()?.let { return@withContext it.image }
                coroutineContext.ensureActive()
                val image = readFrame(context.applicationContext, uri)
                coroutineContext.ensureActive()
                val ttl = if (image == null) 45_000L else 5 * 60_000L
                cache.put(key, Cached(image, android.os.SystemClock.elapsedRealtime() + ttl))
                image
            }
        }
    }

    @androidx.annotation.RequiresApi(27)
    private fun readFrame(context: Context, uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            // A keyframe near 10% usually represents the video better than a black intro frame.
            val milliseconds = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val seekUs = milliseconds?.let { (it / 10).coerceIn(0L, 20_000L) * 1_000L } ?: -1L
            retriever.getScaledFrameAtTime(seekUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, EDGE, EDGE)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
