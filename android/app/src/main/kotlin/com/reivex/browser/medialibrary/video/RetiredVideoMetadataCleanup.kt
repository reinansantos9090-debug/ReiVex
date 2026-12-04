package com.reivex.browser.medialibrary.video

import android.content.Context
import java.io.File

/**
 * Runs after upgrading from the retired network catalog. Only its private stores are
 * removed; local thumbnails, videos, download records, player preferences and history
 * are not part of this migration. Retry next launch if app storage is unavailable.
 */
internal object RetiredVideoMetadataCleanup {
    private val lock = Any()

    fun run(context: Context) = synchronized(lock) {
        val app = context.applicationContext
        val migrations = app.getSharedPreferences("reivex.media.migrations", Context.MODE_PRIVATE)
        if (migrations.getBoolean("retired_video_metadata_v1", false)) return@synchronized
        val cachesRemoved = listOf("verified-metadata-art", "catalog-metadata-art").map {
            val directory = File(app.cacheDir, it)
            !directory.exists() || directory.deleteRecursively()
        }.all { it }
        val settingsRemoved = listOf("reivex.media.metadata.v1", "reivex.media.video.privacy").map {
            val cleared = app.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
            cleared && app.deleteSharedPreferences(it)
        }.all { it }
        if (cachesRemoved && settingsRemoved) migrations.edit().putBoolean("retired_video_metadata_v1", true).apply()
    }
}
