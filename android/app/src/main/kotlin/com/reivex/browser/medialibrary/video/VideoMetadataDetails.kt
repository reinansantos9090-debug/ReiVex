package com.reivex.browser.medialibrary.video

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.reivex.browser.medialibrary.metadata.MediaMetadataDirectory
import com.reivex.browser.medialibrary.metadata.VideoMetadata
import com.reivex.browser.ui.components.VexToggle
import kotlinx.coroutines.CancellationException

internal class OnlineVideoMetadataPreference(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reivex.media.video.privacy", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = prefs.getBoolean("lookup_opt_in", false)
        set(value) { prefs.edit().putBoolean("lookup_opt_in", value).apply() }
}

@Composable
internal fun OnlineVideoMetadataToggle(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Metadados online", style = MaterialTheme.typography.titleSmall)
            Text("Ao abrir um título, só o nome limpo é enviado às fontes públicas. Nenhum arquivo ou caminho é enviado.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        VexToggle(checked = enabled, onCheckedChange = onChange)
    }
}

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

@Composable
internal fun VideoMetadataDetails(video: LocalVideo, series: Boolean, enabled: Boolean) {
    val context = LocalContext.current
    val directory = remember(context) { MediaMetadataDirectory(context) }
    val uriHandler = LocalUriHandler.current
    val query = if (enabled) onlineLookupTitle(video.groupTitle, video.releaseYear) else null
    var result by remember(query, video.releaseYear, series) { mutableStateOf<VideoMetadata?>(null) }
    var lookupInProgress by remember(query, video.releaseYear, series) { mutableStateOf(query != null) }
    var onlineArtwork by remember(query, video.releaseYear, series) { mutableStateOf<Bitmap?>(null) }
    var onlineBanner by remember(query, video.releaseYear, series) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(query, video.releaseYear, series) {
        if (query == null) return@LaunchedEffect
        try {
            result = directory.find(query, video.releaseYear, series)
            lookupInProgress = false
            val matched = result
            try {
                onlineArtwork = matched?.artwork?.let { directory.artwork(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unavailable cover cannot prevent trying a separately licensed banner.
            }
            onlineBanner = matched?.banner?.takeUnless { it.imageUrl == matched.artwork?.imageUrl }
                ?.let { directory.artwork(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missed online search or image must never hide the local video.
        } finally {
            lookupInProgress = false
        }
    }

    val details = result
    val remoteImage = onlineArtwork
    val art = details?.artwork
    fun openPublicPage(address: String) {
        val publicHosts = setOf("ofdb.cc", "www.tvmaze.com", "tvmaze.com", "www.wikidata.org", "commons.wikimedia.org", "anilist.co", "kitsu.app")
        val link = android.net.Uri.parse(address)
        if (link.scheme == "https" && link.host in publicHosts && link.port in setOf(-1, 443)) {
            runCatching { uriHandler.openUri(address) }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val banner = details?.banner
        val bannerImage = onlineBanner
        if (bannerImage != null && banner != null) {
            Image(bannerImage.asImageBitmap(), contentDescription = "Banner via Wikimedia Commons",
                modifier = Modifier.fillMaxWidth().height(130.dp), contentScale = ContentScale.Fit)
            TextButton(onClick = { openPublicPage(banner.page) }) {
                Text("Banner: ${banner.attribution} · ${banner.license} · Wikimedia Commons")
            }
        }
        if (details != null && remoteImage != null && art != null) {
            Image(remoteImage.asImageBitmap(), contentDescription = "Imagem de ${details.title} via Wikimedia Commons",
                modifier = Modifier.fillMaxWidth().height(200.dp), contentScale = ContentScale.Fit)
            TextButton(onClick = { openPublicPage(art.page) }) {
                Text("Imagem: ${art.attribution} · ${art.license} · Wikimedia Commons")
            }
        } else if (bannerImage == null) {
            LocalVideoPreview(video, Modifier.fillMaxWidth(), large = true)
        }
        if (details != null) {
            Text(listOfNotNull(details.title, details.year?.toString()).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium)
            details.scorePercent?.let { value ->
                val note = java.text.NumberFormat.getNumberInstance().apply {
                    minimumFractionDigits = 1
                    maximumFractionDigits = 1
                }.format(value / 10)
                Text("Nota: $note/10", style = MaterialTheme.typography.bodyMedium)
            }
            details.releaseSeason?.let { Text("Exibição: $it", style = MaterialTheme.typography.bodySmall) }
            details.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            details.descriptionCredit?.let { credit ->
                TextButton(onClick = { openPublicPage(credit.url) }) {
                    Text("Sinopse: ${credit.provider} · ${credit.license}")
                }
            }
            if (details.genres.isNotEmpty()) Text(details.genres.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            val totals = listOfNotNull(details.seasonCount?.let { if (it == 1) "1 temporada" else "$it temporadas" },
                details.episodeCount?.let { if (it == 1) "1 episódio" else "$it episódios" })
            if (totals.isNotEmpty()) Text(totals.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { openPublicPage(details.sourceUrl) }) {
                Text("Fonte: ${details.provider} · ${details.license}")
            }
        } else if (lookupInProgress) {
            Text("Consultando metadados públicos…", style = MaterialTheme.typography.bodySmall)
        } else if (query != null) {
            Text("Nenhuma correspondência confirmada. O vídeo local continua disponível.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
