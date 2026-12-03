package com.reivex.browser.downloads

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
    details: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = colors.surfaceContainerHighest,
                    contentColor = colors.onSurfaceVariant,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when (category) {
                                DownloadCategory.VIDEO -> Icons.Filled.Movie
                                DownloadCategory.AUDIO -> Icons.Filled.MusicNote
                                DownloadCategory.IMAGE -> Icons.Filled.Image
                                DownloadCategory.DOCUMENT -> Icons.Filled.Description
                                DownloadCategory.ARCHIVE -> Icons.Filled.FolderZip
                                DownloadCategory.APP -> Icons.Filled.Android
                                DownloadCategory.OTHER -> Icons.Filled.InsertDriveFile
                            },
                            contentDescription = null, // The category is decorative; the title identifies the file.
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Text(
                    text = name, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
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
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    content = details,
                )
                primaryAction?.invoke()
            }
            when (progress) {
                is DownloadCardProgress.Fraction -> LinearProgressIndicator(
                    progress = { progress.value },
                    modifier = Modifier.fillMaxWidth().padding(end = 4.dp, top = 3.dp),
                )
                DownloadCardProgress.Indeterminate -> LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(end = 4.dp, top = 3.dp),
                )
                DownloadCardProgress.Hidden -> Unit
            }
        }
    }
}

@Composable
internal fun DownloadCardPrimaryAction(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        content = content,
    )
}
