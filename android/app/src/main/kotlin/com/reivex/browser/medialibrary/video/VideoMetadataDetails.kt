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
import com.reivex.browser.medialibrary.metadata.CatalogArtwork
import com.reivex.browser.medialibrary.metadata.ClearedArtwork
import com.reivex.browser.medialibrary.metadata.MediaMetadataDirectory
import com.reivex.browser.medialibrary.metadata.VideoMetadata
import com.reivex.browser.ui.components.VexToggle
import kotlinx.coroutines.CancellationException

private data class ArtworkPresentation(val bitmap: Bitmap, val page: String, val note: String)

private suspend fun loadArtworkPresentation(
    directory: MediaMetadataDirectory,
    catalog: CatalogArtwork?,
    cleared: ClearedArtwork?,
    label: String,
): ArtworkPresentation? {
    if (catalog != null) {
        try {
            directory.artwork(catalog)?.let {
                return ArtworkPresentation(it, catalog.page, "$label: catálogo ${catalog.provider}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Use the separately checked Commons file or local thumbnail when the catalog CDN fails.
        }
    }
    if (cleared != null) {
        try {
            directory.artwork(cleared)?.let {
                return ArtworkPresentation(it, cleared.page,
                    "$label licenciada: ${cleared.attribution} · ${cleared.license} · Wikimedia Commons")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the local thumbnail available when Commons cannot be reached.
        }
    }
    return null
}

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
            Text("Ao abrir um título, enviamos o nome limpo às fontes públicas. Se identificarmos o episódio, consultamos a página que o inclui. Nenhum arquivo ou caminho é enviado.",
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
    var artworkNote by remember(query, video.releaseYear, series) { mutableStateOf<String?>(null) }
    var artworkPage by remember(query, video.releaseYear, series) { mutableStateOf<String?>(null) }
    var bannerNote by remember(query, video.releaseYear, series) { mutableStateOf<String?>(null) }
    var bannerPage by remember(query, video.releaseYear, series) { mutableStateOf<String?>(null) }
    val episodePageOffset = if (series) video.episode?.takeIf { it.isFinite() && it % 1.0 == 0.0 }
        ?.toInt()?.takeIf { it in 1..10_000 }?.let { ((it - 1) / 20) * 20 } else null
    LaunchedEffect(query, video.releaseYear, series, episodePageOffset) {
        if (query == null) return@LaunchedEffect
        try {
            val matched = directory.find(query, video.releaseYear, series, episodePageOffset?.plus(1))
            result = matched
            lookupInProgress = false
            val cover = loadArtworkPresentation(directory, matched?.catalogArtwork, matched?.artwork, "Imagem")
            onlineArtwork = cover?.bitmap
            artworkNote = cover?.note
            artworkPage = cover?.page
            val banner = loadArtworkPresentation(directory, matched?.catalogBanner, matched?.banner, "Banner")
            onlineBanner = banner?.bitmap
            bannerNote = banner?.note
            bannerPage = banner?.page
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
    val bannerImage = onlineBanner
    fun openPublicPage(address: String) {
        val publicHosts = setOf("ofdb.cc", "www.tvmaze.com", "tvmaze.com", "www.wikidata.org", "commons.wikimedia.org", "anilist.co", "kitsu.app")
        val link = android.net.Uri.parse(address)
        if (link.scheme == "https" && link.host in publicHosts && link.port in setOf(-1, 443)) {
            runCatching { uriHandler.openUri(address) }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (bannerImage != null && bannerNote != null && bannerPage != null) {
            Image(bannerImage.asImageBitmap(), contentDescription = bannerNote,
                modifier = Modifier.fillMaxWidth().height(130.dp), contentScale = ContentScale.Fit)
            TextButton(onClick = { openPublicPage(bannerPage!!) }) {
                Text(bannerNote!!)
            }
        }
        if (details != null && remoteImage != null && artworkNote != null && artworkPage != null) {
            Image(remoteImage.asImageBitmap(), contentDescription = "${artworkNote} de ${details.title}",
                modifier = Modifier.fillMaxWidth().height(200.dp), contentScale = ContentScale.Fit)
            TextButton(onClick = { openPublicPage(artworkPage!!) }) {
                Text(artworkNote!!)
            }
        } else if (remoteImage == null) {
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
            val dates = listOfNotNull(details.premiereDate, details.finaleDate).distinct()
            if (dates.isNotEmpty()) Text("Datas: ${dates.joinToString(" – ")}", style = MaterialTheme.typography.bodySmall)
            details.episodeLengthMinutes?.let { Text("Duração média: $it min", style = MaterialTheme.typography.bodySmall) }
            details.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            details.descriptionCredit?.let { credit ->
                TextButton(onClick = { openPublicPage(credit.url) }) {
                    Text("Sinopse: ${credit.provider} · ${credit.sourceLabel}")
                }
            }
            details.supplementalCredit?.let { credit ->
                TextButton(onClick = { openPublicPage(credit.url) }) {
                    Text("Complemento: ${credit.provider} · ${credit.sourceLabel}")
                }
            }
            if (details.genres.isNotEmpty()) Text(details.genres.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            val totals = listOfNotNull(details.seasonCount?.let { if (it == 1) "1 temporada" else "$it temporadas" },
                details.episodeCount?.let { if (it == 1) "1 episódio" else "$it episódios" })
            if (totals.isNotEmpty()) Text(totals.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            val currentPage = details.episodeDetails.takeIf { details.episodePageOffset == episodePageOffset }.orEmpty()
            val observedSeasons = currentPage.mapNotNull { it.seasonNumber }.distinct().sorted()
            if (observedSeasons.isNotEmpty()) {
                Text("Temporadas identificadas na página consultada: ${observedSeasons.joinToString()}",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (currentPage.isNotEmpty()) {
                val localEpisode = video.episode?.toInt()?.takeIf { it in 1..10_000 }
                val pageLabel = localEpisode?.let { "próximos ao episódio $it" } ?: "da página consultada"
                Text("Episódios $pageLabel (${currentPage.size}):",
                    style = MaterialTheme.typography.titleSmall)
                currentPage.take(20).forEach { episode ->
                    val heading = buildString {
                        episode.seasonNumber?.let { append("T$it · ") }
                        append("E${episode.number}")
                        episode.title?.let { append(" · $it") }
                        episode.airDate?.let { append(" · $it") }
                    }
                    Text(heading, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = { openPublicPage(details.sourceUrl) }) {
                Text("Fonte: ${details.provider} · ${details.sourceLabel}")
            }
        } else if (lookupInProgress) {
            Text("Consultando metadados públicos…", style = MaterialTheme.typography.bodySmall)
        } else if (query != null) {
            Text("Nenhuma correspondência confirmada. O vídeo local continua disponível.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
