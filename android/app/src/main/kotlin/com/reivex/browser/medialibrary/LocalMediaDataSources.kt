package com.reivex.browser.medialibrary

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.extractor.ExtractorsFactory

/** Media files may declare playlists or external segments; library players never open the network. */
@UnstableApi
internal fun localMediaDataSources(context: Context): DataSource.Factory =
    ProgressiveMediaDataSourceFactory(context.applicationContext)

@UnstableApi
internal fun localMediaExtractorsFactory(context: Context): ExtractorsFactory =
    ProgressiveMediaExtractorsFactory(context.applicationContext)
