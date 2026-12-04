package com.reivex.browser.medialibrary.video.player

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory

/** Internal integration seam for the app-owned local/progressive extractor policy. */
@UnstableApi
internal fun interface LocalPlayerExtractorsFactory {
    fun create(context: Context): ExtractorsFactory
}

@UnstableApi
internal val LocalPlayerExtractors = staticCompositionLocalOf<LocalPlayerExtractorsFactory> {
    LocalPlayerExtractorsFactory { DefaultExtractorsFactory() }
}
