package com.reivex.browser.medialibrary

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import com.reivex.browser.downloads.ProgressiveTransferRegistry
import com.reivex.browser.torrent.ProgressiveTorrentRegistry

/** Keeps a partial Matroska stream at its first cluster until playback has a complete index. */
@UnstableApi
internal class ProgressiveMediaExtractorsFactory(context: Context) : ExtractorsFactory {
    private val app = context.applicationContext
    private val regular = DefaultExtractorsFactory()
    private val growing = DefaultExtractorsFactory()
        .setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)

    override fun createExtractors(): Array<Extractor> = regular.createExtractors()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val observed = (ProgressiveTransferRegistry.find(app, uri) ?: ProgressiveTorrentRegistry.find(app, uri))?.snapshot()
        val activePartial = observed != null && observed.transferState !in setOf("COMPLETE", "READY", "SAVED")
        return (if (activePartial) growing else regular).createExtractors(uri, responseHeaders)
    }

    override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): ExtractorsFactory {
        regular.setSubtitleParserFactory(factory)
        growing.setSubtitleParserFactory(factory)
        return this
    }
}
