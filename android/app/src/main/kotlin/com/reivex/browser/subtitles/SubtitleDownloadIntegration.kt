package com.reivex.browser.subtitles

import com.reivex.browser.downloads.DownloadItem
import com.reivex.browser.downloads.DownloadStore
import android.content.Context
import com.reivex.browser.downloads.selectedDownloadTree

/** Queues only a direct subtitle URL explicitly supplied by the user. */
object SubtitleDownloadIntegration {
    /** Reuse the video's selected SAF folder only while its read/write grant remains valid. */
    fun accessibleVideoFolder(context: Context, item: DownloadItem): String =
        selectedDownloadTree(context, item.json.optString("destination"))?.toString().orEmpty()

    /**
     * Queue a subtitle beside the chosen video's basename using ReiVex's normal
     * download destination policy. No video filename/hash is sent anywhere by
     * this helper; `videoName` is used only to name the output file locally.
     * Authentication cookies and browser headers are deliberately not copied.
     *
     * Pass a non-empty SAF destination only after the user selected it. A blank
     * destination delegates to the same default behavior as ordinary downloads.
     */
    suspend fun enqueueUserProvidedUrl(
        store: DownloadStore,
        videoName: String,
        subtitleUrl: String,
        destination: String = "",
        language: String? = null,
    ): DownloadItem {
        val direct = SubtitleSidecarPolicy.directSubtitle(subtitleUrl, videoName, language)
            ?: throw IllegalArgumentException("Use um link direto HTTP(S) para um arquivo SRT, VTT, ASS, SSA ou TTML.")
        return store.enqueue(
            url = direct.url,
            name = direct.outputName,
            destination = destination,
            expectedHash = "",
            hashType = "SHA-256",
            headers = emptyMap(),
            automaticName = false,
        )
    }
}
