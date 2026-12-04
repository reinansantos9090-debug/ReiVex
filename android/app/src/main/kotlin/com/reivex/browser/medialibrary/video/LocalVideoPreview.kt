package com.reivex.browser.medialibrary.video

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun LocalVideoPreview(video: LocalVideo?, modifier: Modifier = Modifier, large: Boolean = false) {
    val frame = rememberLocalVideoPreview(video)
    Box(modifier, contentAlignment = Alignment.Center) {
        if (frame != null) Image(
            bitmap = frame.asImageBitmap(),
            contentDescription = if (large) "Miniatura do vídeo local" else null,
            contentScale = if (large) ContentScale.Fit else ContentScale.Crop,
            modifier = if (large) Modifier.fillMaxWidth().height(144.dp) else Modifier.matchParentSize(),
        ) else if (!large) Icon(Icons.Filled.Movie, contentDescription = null, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun rememberLocalVideoPreview(video: LocalVideo?): Bitmap? {
    val context = LocalContext.current
    var frame by remember(video?.uri, video?.sizeBytes) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(video?.uri, video?.sizeBytes) {
        frame = video?.let { LocalVideoThumbnails.read(context, it.uri, it.sizeBytes) }
    }
    return frame
}
