package com.reivex.browser.downloads

import com.reivex.browser.ui.theme.ReiVexOriginalPlayerTheme
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.media3.common.MediaItem
import com.reivex.browser.medialibrary.archive.ArchiveLibraryPane
import com.reivex.browser.medialibrary.music.MusicLibraryPane
import com.reivex.browser.medialibrary.packages.ApkLibraryPane
import com.reivex.browser.medialibrary.video.ReiVexPlayerContent
import com.reivex.browser.medialibrary.video.createPlayerContentRequest
import com.reivex.browser.medialibrary.video.LocalVideo
import com.reivex.browser.medialibrary.video.LocalVideoCatalog
import com.reivex.browser.medialibrary.video.episodePlaybackQueue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.media3.common.util.UnstableApi
import com.reivex.browser.medialibrary.viewers.DocumentLibraryPane
import com.reivex.browser.medialibrary.viewers.ImageLibraryPane

internal val libraryToolCategories = setOf(
    FileLibraryCategory.VIDEOS,
    FileLibraryCategory.MUSIC,
    FileLibraryCategory.IMAGES,
    FileLibraryCategory.OTHER,
)

/** Dispatch only app-owned completed downloads, never a caller-supplied intent URI. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LocalFileLibraryViewer(
    category: FileLibraryCategory,
    selected: Uri?,
    files: List<Uri>,
    onBack: () -> Unit,
    subtitles: Map<Uri, List<MediaItem.SubtitleConfiguration>> = emptyMap(),
    selectedPartial: LocalVideo? = null,
) {
    when (category) {
        FileLibraryCategory.VIDEOS -> {
            val context = LocalContext.current
            val videos by produceState<List<LocalVideo>?>(null, context, files) {
                value = withContext(Dispatchers.IO) { LocalVideoCatalog.from(context.contentResolver, files) }
            }
            val local = videos
            val current = selectedPartial ?: local?.firstOrNull { it.uri == selected }
            when {
                local == null -> androidx.compose.material3.CircularProgressIndicator()
                current == null -> com.reivex.browser.ui.components.VexEmptyState(
                    title = "Vídeo indisponível", message = "Confira se o arquivo ainda está acessível.",
                    action = { androidx.compose.material3.TextButton(onClick = onBack) { androidx.compose.material3.Text("Voltar") } },
                )
                else -> ReiVexOriginalPlayerTheme {
                    ReiVexPlayerContent(
                        request = createPlayerContentRequest(current,
                            episodePlaybackQueue(current, local.filter { it.groupTitle.equals(current.groupTitle, ignoreCase = true) }),
                            subtitles),
                        onExit = onBack,
                    )
                }
            }
        }
        FileLibraryCategory.MUSIC -> MusicLibraryPane(selected, files, onBack)
        FileLibraryCategory.IMAGES -> ImageLibraryPane(selected, files, onBack)
        FileLibraryCategory.DOCUMENTS -> DocumentLibraryPane(selected, files, onBack)
        FileLibraryCategory.APKS -> ApkLibraryPane(selected, files, onBack)
        FileLibraryCategory.OTHER -> ArchiveLibraryPane(selected, files, onBack)
    }
}
