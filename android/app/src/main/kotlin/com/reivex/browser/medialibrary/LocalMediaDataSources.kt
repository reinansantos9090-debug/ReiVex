package com.reivex.browser.medialibrary

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource

/** Media files may declare playlists or external segments; library players never open the network. */
@UnstableApi
internal fun localMediaDataSources(context: Context): DataSource.Factory =
    DataSource.Factory { ContentDataSource(context.applicationContext) }
