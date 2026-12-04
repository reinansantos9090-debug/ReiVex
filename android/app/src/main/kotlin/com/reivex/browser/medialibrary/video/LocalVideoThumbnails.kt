package com.reivex.browser.medialibrary.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Bounded local previews. Never decode an original-size frame on older compatibility paths. */
internal object LocalVideoThumbnails {
    private const val EDGE = 320
    private const val MAX_CACHE_BYTES = 6 * 1024 * 1024
    private const val IDENTITY_TTL_MS = 2_000L
    private val cacheLock = Any()
    private val workers = Semaphore(2)
    private data class Cached(val image: Bitmap?, val expiresAt: Long)
    private data class MeasuredIdentity(val value: String, val expiresAt: Long)
    private val cache = object : LruCache<String, Cached>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Cached): Int = value.image?.allocationByteCount ?: 512
    }
    private val identityCache = object : LruCache<String, MeasuredIdentity>(256) {}

    suspend fun read(context: Context, uri: Uri, sizeBytes: Long?): Bitmap? {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT < 27 || !LocalVideoCatalog.isLocalReadableUri(uri) ||
            !VideoLibraryPreferences(app).thumbnailsEnabled) return null
        val generation = cacheGeneration
        return workers.withPermit {
            withContext(Dispatchers.IO) {
                val key = measuredIdentity(app, uri, sizeBytes)
                fun recent() = cache.get(key)?.takeIf { it.expiresAt >= android.os.SystemClock.elapsedRealtime() }
                recent()?.let { return@withContext it.image }
                coroutineContext.ensureActive()
                val image = readFrame(app, uri)
                coroutineContext.ensureActive()
                val ttl = if (image == null) 45_000L else 5 * 60_000L
                synchronized(cacheLock) {
                    if (generation == cacheGeneration) cache.put(key, Cached(image, android.os.SystemClock.elapsedRealtime() + ttl))
                }
                image
            }
        }
    }

    @Volatile private var cacheGeneration: Long = 0L

    internal fun cacheSizeBytes(): Long = synchronized(cacheLock) { cache.size().toLong() }

    internal fun clearCache(): Long = synchronized(cacheLock) {
        cacheGeneration++
        identityCache.evictAll()
        cache.size().toLong().also { cache.evictAll() }
    }

    /** Provider size and modification time distinguish replaced files even when their URI is stable. */
    private fun measuredIdentity(context: Context, uri: Uri, fallbackSize: Long?): String {
        val normalizedUri = uri.normalizeScheme().toString()
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        synchronized(cacheLock) {
            identityCache.get(normalizedUri)?.takeIf { it.expiresAt > nowElapsed }?.let { return it.value }
            identityCache.remove(normalizedUri)
        }
        var measuredSize: Long? = null
        var modifiedSeconds: Long? = null
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) measuredSize = cursor.getLong(sizeColumn)
                    val modifiedColumn = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    if (modifiedColumn >= 0 && !cursor.isNull(modifiedColumn)) modifiedSeconds = cursor.getLong(modifiedColumn)
                }
            }
        }
        val value = stableVideoArtworkIdentity(uri, measuredSize ?: fallbackSize, modifiedSeconds)
        synchronized(cacheLock) {
            identityCache.put(normalizedUri, MeasuredIdentity(value, nowElapsed + IDENTITY_TTL_MS))
        }
        return value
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

internal fun stableVideoArtworkIdentity(uri: Uri, measuredSizeBytes: Long?, modifiedSeconds: Long?): String =
    listOf(uri.normalizeScheme().toString(), measuredSizeBytes ?: -1L, modifiedSeconds ?: -1L).joinToString("|")
