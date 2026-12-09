package com.reivex.browser.medialibrary.viewers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.medialibrary.archive.libraryFileName
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class ImageFile(val uri: Uri, val name: String, val album: String)
private data class ImageState(val image: Bitmap? = null, val finished: Boolean = false)

private object LocalImageMemory {
    val thumbnails = object : LruCache<Pair<Uri, Int>, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: Pair<Uri, Int>, value: Bitmap) = value.byteCount
    }
}

private suspend fun loadImage(context: Context, uri: Uri, limit: Int): Bitmap? = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") return@withContext null
    val key = uri to limit
    LocalImageMemory.thumbnails.get(key)?.let { return@withContext it }
    runCatching {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest !in 1..65_536 || minOf(bounds.outWidth, bounds.outHeight) < 1) return@runCatching null
        var scale = 1
        while (longest / scale > limit) scale *= 2
        resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = scale })
        }?.also { LocalImageMemory.thumbnails.put(key, it) }
    }.getOrNull()
}

@Composable
internal fun ImageLibraryPane(selected: Uri?, files: List<Uri>, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val rows by produceState<List<ImageFile>?>(null, files) {
        value = withContext(Dispatchers.IO) {
            files.distinct().filter { it.scheme == "content" }.map { uri ->
                ensureActive()
                val album = if (uri.authority == MediaStore.AUTHORITY) runCatching {
                    context.contentResolver.query(uri, arrayOf(MediaStore.Images.ImageColumns.BUCKET_DISPLAY_NAME),
                        null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull() else null
                ImageFile(uri, libraryFileName(context, uri), album?.takeIf(String::isNotBlank) ?: "Baixados")
            }
        }
    }
    var current by rememberSaveable(selected) { mutableStateOf(selected?.toString()) }
    var query by rememberSaveable { mutableStateOf("") }
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    var albumMenu by remember { mutableStateOf(false) }
    var slides by rememberSaveable { mutableStateOf(false) }
    var byName by rememberSaveable { mutableStateOf(false) }
    val albums = remember(rows) { rows.orEmpty().map { it.album }.distinct().sorted() }
    val visible = remember(rows, album, query, byName) {
        rows.orEmpty().filter { (album == null || it.album == album) && it.name.contains(query.trim(), true) }
            .let { if (byName) it.sortedBy { row -> row.name.lowercase() } else it }
    }
    val index = visible.indexOfFirst { it.uri.toString() == current }
    val item = visible.getOrNull(index)
    fun back() {
        slides = false
        if (current != null && selected == null) current = null else onBack()
    }
    BackHandler(current != null) { back() }
    LaunchedEffect(slides, current, visible) {
        if (slides && visible.size > 1) {
            delay(3500)
            current = visible[(index + 1).coerceAtLeast(0) % visible.size].uri.toString()
        }
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(if (current == null) "Imagens" else "Visualização", item?.name, ::back, actions = {
            if (current != null && visible.size > 1) IconButton(onClick = { slides = !slides }) {
                Icon(if (slides) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (slides) "Pausar apresentação" else "Iniciar apresentação")
            }
            if (current == null) Box {
                IconButton(onClick = { albumMenu = true }) { Icon(Icons.Filled.FilterList, "Álbuns e ordem") }
                DropdownMenu(albumMenu, { albumMenu = false }) {
                    DropdownMenuItem(text = { Text("Todos os álbuns") }, leadingIcon = { Icon(Icons.Rounded.PhotoAlbum, contentDescription = null) }, onClick = { album = null; albumMenu = false })
                    albums.forEach { name ->
                        DropdownMenuItem(text = { Text(name) }, onClick = { album = name; albumMenu = false })
                    }
                    DropdownMenuItem(text = { Text(if (byName) "Ordenar por data" else "Ordenar por nome") },
                        onClick = { byName = !byName; albumMenu = false })
                }
            }
        })
        if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (current == null) {
            OutlinedTextField(query, { query = it.take(160) }, label = { Text("Buscar imagens") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            if (visible.isEmpty() && rows != null) VexEmptyState("Nenhuma imagem", "Tente outro álbum ou nome.")
            LazyVerticalGrid(GridCells.Adaptive(136.dp), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visible, key = { it.uri.toString() }) { photo ->
                    val tile by produceState<Bitmap?>(null, photo.uri) { value = loadImage(context, photo.uri, 360) }
                    Surface(onClick = { current = photo.uri.toString() }, shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            Box(Modifier.fillMaxWidth().aspectRatio(1.15f), contentAlignment = Alignment.Center) {
                                val bitmap = tile
                                if (bitmap == null) Icon(Icons.Filled.Image, null)
                                else Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Text(photo.name, Modifier.padding(10.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        }
                    }
                }
            }
        } else if (item != null) {
            val state by key(item.uri) {
                produceState(ImageState()) {
                    value = ImageState(loadImage(context, item.uri, 1500), true)
                }
            }
            var scale by remember(item.uri) { mutableFloatStateOf(1f) }
            var offset by remember(item.uri) { mutableStateOf(Offset.Zero) }
            val transform = rememberTransformableState { zoom, pan, _ ->
                scale = (scale * zoom).coerceIn(1f, 5f)
                offset = if (scale <= 1f) Offset.Zero else Offset(
                    (offset.x + pan.x).coerceIn(-1600f, 1600f), (offset.y + pan.y).coerceIn(-1600f, 1600f))
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                val image = state.image
                when {
                    image != null -> Image(image.asImageBitmap(), item.name, Modifier.fillMaxSize().transformable(transform)
                        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                        contentScale = ContentScale.Fit)
                    state.finished -> VexEmptyState("Imagem indisponível", "Formato não compatível ou arquivo sem acesso.")
                    else -> CircularProgressIndicator()
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(enabled = index > 0, onClick = { current = visible[index - 1].uri.toString() }) { Text("Anterior") }
                TextButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("Redefinir zoom") }
                TextButton(enabled = index in 0 until visible.lastIndex, onClick = { current = visible[index + 1].uri.toString() }) { Text("Próxima") }
            }
        } else if (rows != null) VexEmptyState("Imagem indisponível", "Volte e escolha outra imagem.")
    }
}
