package com.reivex.browser.downloads

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.media3.common.MediaItem
import com.reivex.browser.medialibrary.archive.ArchiveLibraryPane
import com.reivex.browser.medialibrary.music.MusicLibraryPane
import com.reivex.browser.medialibrary.packages.ApkLibraryPane
import com.reivex.browser.medialibrary.video.VideoLibraryPane
import com.reivex.browser.medialibrary.viewers.DocumentLibraryPane
import com.reivex.browser.medialibrary.viewers.ImageLibraryPane

internal val libraryToolCategories = setOf(
    FileLibraryCategory.VIDEOS,
    FileLibraryCategory.MUSIC,
    FileLibraryCategory.IMAGES,
    FileLibraryCategory.OTHER,
)

/** Dispatch only app-owned completed downloads, never a caller-supplied intent URI. */
@Composable
internal fun LocalFileLibraryViewer(
    category: FileLibraryCategory,
    selected: Uri?,
    files: List<Uri>,
    onBack: () -> Unit,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>> = emptyMap(),
) {
    when (category) {
        FileLibraryCategory.VIDEOS -> VideoLibraryPane(selected, files, onBack, subtitles = subtitles)
        FileLibraryCategory.MUSIC -> MusicLibraryPane(selected, files, onBack)
        FileLibraryCategory.IMAGES -> ImageLibraryPane(selected, files, onBack)
        FileLibraryCategory.DOCUMENTS -> DocumentLibraryPane(selected, files, onBack)
        FileLibraryCategory.APKS -> ApkLibraryPane(selected, files, onBack)
        FileLibraryCategory.OTHER -> ArchiveLibraryPane(selected, files, onBack)
    }
}
