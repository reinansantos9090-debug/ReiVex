package com.reivex.browser.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A local file-type glyph, not a thumbnail: no source, decoder or disk access in a list item. */
@Composable
internal fun DownloadFileCard(
    name: String,
    category: DownloadCategory,
    progress: DownloadCardProgress = DownloadCardProgress.Hidden,
    menu: (@Composable () -> Unit)? = null,
    primaryAction: (@Composable () -> Unit)? = null,
    fullFilename: Boolean = false,
    progressAtBottom: Boolean = true,
    progressHeightDp: Int = 4,
    onOpenQueue: (() -> Unit)? = null,
    preview: (@Composable () -> Unit)? = null,
    onOpenFile: (() -> Unit)? = null,
    details: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().background(colors.surfaceContainerLow, MaterialTheme.shapes.large).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
            @Composable
            fun progressBar() {
                when (progress) {
                    is DownloadCardProgress.Fraction -> LinearProgressIndicator(
                        progress = { progress.value },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(progressHeightDp.coerceIn(2, 12).dp),
                        trackColor = colors.surfaceContainerHighest,
                    )
                    DownloadCardProgress.Indeterminate -> LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(progressHeightDp.coerceIn(2, 12).dp),
                        trackColor = colors.surfaceContainerHighest,
                    )
                    DownloadCardProgress.Hidden -> Unit
                }
            }
            if (!progressAtBottom) progressBar()
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val fileIcon = when (category) {
                    DownloadCategory.VIDEO -> Icons.Rounded.Movie
                    DownloadCategory.AUDIO -> Icons.Rounded.MusicNote
                    DownloadCategory.IMAGE -> Icons.Rounded.Image
                    DownloadCategory.DOCUMENT -> Icons.Rounded.Description
                    DownloadCategory.ARCHIVE -> Icons.Rounded.FolderZip
                    DownloadCategory.APP -> Icons.Rounded.Android
                    DownloadCategory.OTHER -> Icons.Rounded.InsertDriveFile
                }
                if (preview != null) {
                    preview()
                } else if (onOpenQueue != null) {
                    IconButton(onClick = onOpenQueue, modifier = Modifier.size(48.dp)) {
                        Icon(fileIcon, contentDescription = "Abrir fila de downloads", tint = colors.onSurfaceVariant)
                    }
                } else {
                    Icon(fileIcon, contentDescription = null, modifier = Modifier.padding(horizontal = 8.dp).size(24.dp),
                        tint = colors.onSurfaceVariant)
                }
                Text(
                    text = name, modifier = Modifier.weight(1f).then(
                        if (onOpenFile == null) Modifier else Modifier.clickable(onClick = onOpenFile)
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (fullFilename) 12 else 3,
                    overflow = if (fullFilename) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
                menu?.invoke()
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = details,
                )
                primaryAction?.invoke()
            }
            if (progressAtBottom) progressBar()
        }
}

@Composable
internal fun DownloadCardPrimaryAction(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        content = content,
    )
}
